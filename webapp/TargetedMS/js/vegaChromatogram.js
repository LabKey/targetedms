/*
 * Copyright (c) 2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */
// Draws chromatograms in the browser with Vega-Lite
if (!LABKEY.targetedms) {
    LABKEY.targetedms = {};
}

LABKEY.targetedms.VegaChromatogram = {
    // Per-element chart state, so a redraw can release the previous view
    charts: new WeakMap(),

    // Per-legend-element state: its charts and the selected series
    sharedLegends: new WeakMap(),

    // Charts that get the same legendElement share one legend there, and have none of their own
    // hideLabels: leave out the title and the x-axis label, but keep them in exports
    render: function (chartUrl, targetElement, legendElement, hideLabels) {
        if (!targetElement)
            return;
        const me = this;
        me.dispose(targetElement);

        targetElement.innerText = 'Loading...';
        targetElement.classList.add('exportable-plot');

        const state = { disposed: false, legendElement: legendElement, hideLabels: hideLabels };
        me.charts.set(targetElement, state);

        state.load = function () {
            me.load(chartUrl, targetElement, state);
        };

        // Draw visible charts first, then the others without waiting for a scroll
        state.observer = new IntersectionObserver(function (entries) {
            if (entries.some(function (e) { return e.isIntersecting; })) {
                me.startLoad(state);
            }
            else if (me.waiting.indexOf(state) < 0) {
                me.waiting.push(state);
                me.loadWaiting();
            }
        });
        state.observer.observe(targetElement);
    },

    waiting: [],
    loadCount: 0,
    MAX_LOADS: 4,

    startLoad: function (state) {
        this.stopWaiting(state);
        this.loadCount++;
        state.load();
    },

    stopWaiting: function (state) {
        state.observer.disconnect();
        this.waiting = this.waiting.filter(function (s) { return s !== state; });
    },

    loadWaiting: function () {
        while (this.waiting.length && this.loadCount < this.MAX_LOADS)
            this.startLoad(this.waiting[0]);
    },

    loadDone: function () {
        this.loadCount--;
        this.loadWaiting();
    },

    dispose: function (targetElement) {
        const state = this.charts.get(targetElement);
        if (!state)
            return;
        state.disposed = true;
        this.stopWaiting(state);
        if (state.view)
            state.view.finalize();
        const shared = this.sharedLegends.get(state.legendElement);
        if (shared)
            shared.charts.delete(targetElement);
        this.charts.delete(targetElement);
    },

    load: function (chartUrl, targetElement, state) {
        const me = this;
        const params = new URL(chartUrl, window.location.origin).searchParams;
        const width = parseInt(params.get('chartWidth') || '400', 10);
        const height = parseInt(params.get('chartHeight') || '400', 10);
        const fail = function () {
            if (!state.disposed)
                targetElement.innerText = 'Failed to load';
            me.loadDone();
        };

        LABKEY.Ajax.request({
            url: chartUrl + '&format=vega' + (state.legendElement ? '&legend=false' : ''),
            failure: fail,
            success: function (xhr) {
                if (state.disposed) {
                    me.loadDone();
                    return;
                }
                try {
                    const data = JSON.parse(xhr.responseText);
                    const runtime = me.parseChart(state.hideLabels ? Object.assign({}, data, { xLabel: null }) : data, width, height, false);

                    // Title is page text, so users can select and copy it
                    const title = document.createElement('div');
                    title.style.cssText = 'text-align: center; white-space: pre-line; word-break: break-word';
                    title.textContent = state.hideLabels ? '' : data.title || '';
                    const host = document.createElement('div');
                    host.style.position = 'relative';
                    targetElement.replaceChildren(title, host);

                    const plot = document.createElement('div');
                    host.appendChild(plot);
                    state.view = new vega.View(runtime, { renderer: 'svg', container: plot });
                    state.view.runAsync().then(function () {
                        if (state.disposed) {
                            me.loadDone();
                            return;
                        }
                        me.addHover(host, plot, state.view, data);
                        me.addZoom(host, plot, state.view, data);
                        if (state.legendElement)
                            me.addToSharedLegend(state.legendElement, targetElement, state.view, me.allSeries(data.panels));
                        me.addExportIcons(targetElement, data, width, height);
                        me.loadDone();
                    }).catch(fail);
                }
                catch (e) {
                    console.error(e);
                    fail();
                }
            }
        });
    },

    addToSharedLegend: function (legendElement, targetElement, view, series) {
        if (!this.sharedLegends.has(legendElement))
            this.sharedLegends.set(legendElement, { charts: new Map(), selected: null });
        const shared = this.sharedLegends.get(legendElement);
        shared.charts.set(targetElement, { view: view, series: series });

        // A chart can lack some series, so combine them, and start with the longest list
        const colors = new Map();
        Array.from(shared.charts.values())
                .sort(function (a, b) { return b.series.length - a.series.length; })
                .forEach(function (chart) {
                    chart.series.forEach(function (s) {
                        if (!colors.has(s.key))
                            colors.set(s.key, s.color);
                    });
                });
        if (!colors.has(shared.selected))
            shared.selected = null;

        const cells = [];
        const update = function () {
            cells.forEach(function (cell) { cell.style.opacity = !shared.selected || cell.dataset.series === shared.selected ? 1 : 0.35; });
            shared.charts.forEach(function (chart) { chart.view.signal('legendSel_s_legend', shared.selected).runAsync(); });
        };

        const table = document.createElement('table');
        table.align = 'center';
        let row;
        colors.forEach(function (color, key) {
            if (cells.length % 3 === 0)
                row = table.insertRow();
            const cell = row.insertCell();
            cell.style.cssText = 'white-space: nowrap; padding: 0 10px; cursor: pointer';
            cell.dataset.series = key;
            const swatch = document.createElement('span');
            swatch.style.color = color;
            swatch.textContent = '\u2588 \u00a0';
            cell.append(swatch, key);
            // A second click on the same entry clears the selection
            cell.addEventListener('click', function () {
                shared.selected = shared.selected === key ? null : key;
                update();
            });
            cells.push(cell);
        });
        legendElement.replaceChildren(table);
        update();
    },

    parseChart: function (data, width, height, forExport) {
        const me = this;
        const spec = vegaLite.compile(me.buildSpec(data, width, height, forExport)).spec;
        const panels = me.visiblePanels(data);
        // Vega legends can only align entries in columns, so draw our own with packed rows
        delete spec.legends;
        me.addZoomSignals(spec, data, panels);
        if (data.legend === false) {
            // Only the shared legend sets the selection, so ignore clicks on the plot
            delete spec.signals.find(function (s) { return s.name === 'legendSel_s_legend'; }).on;
        }
        if (panels.length && data.legend !== false) {
            const legend = me.legendMarks(me.legendLayout(me.allSeries(panels), me.legendBoxWidth(panels, width)));
            (panels.length > 1 ? spec.marks[panels.length - 1] : spec).marks.push(legend);
        }
        return vega.parse(spec);
    },

    // Axis ranges and number formats are signals, so a zoom can change them without a new chart
    addZoomSignals: function (spec, data, panels) {
        const me = this;
        const bind = function (scaleName, signalName, domain) {
            spec.scales.find(function (s) { return s.name === scaleName; }).domain = { signal: signalName };
            if (!spec.signals.some(function (s) { return s.name === signalName; }))
                spec.signals.push({ name: signalName, value: domain });
        };
        spec.signals = spec.signals || [];
        spec.signals.push({ name: 'zoomXFormat', value: null });
        (panels.length ? panels : data.panels.slice(0, 1)).forEach(function (p, i) {
            const prefix = panels.length > 1 ? 'concat_' + i + '_' : '';
            bind(prefix + 'x', 'zoomX', data.xDomain);
            bind(prefix + 'y', 'zoomY' + i, p.yDomain);
            spec.signals.push({ name: 'zoomYFormat' + i, value: me.yFormat(p) });
        });
    },

    yFormat: function (p) {
        const yMax = (p.yDomain[1] - p.yDomain[0]) / (p.yScale || 1);
        return yMax > 10000 ? '.3~e' : (yMax > 100 ? ',.0f' : ',.1f');
    },

    visiblePanels: function (data) {
        return data.panels.filter(function (p) { return p.series.length > 0; });
    },

    // Split graphs share one legend, as in JFreeChart
    allSeries: function (panels) {
        return panels.reduce(function (all, p) { return all.concat(p.series); }, []);
    },

    // Same legend look as JFreeChart: 14px line samples, 12px Tahoma labels, black box
    LEGEND: { line: 14, gap: 4, padding: 4, rowHeight: 20, axisHeight: 38, font: 'Tahoma, Verdana, sans-serif', fontSize: 12, color: '#404040' },

    // The box ends at the plot's right edge and spans the y axis on the left
    legendBoxWidth: function (panels, width) {
        return width - (panels.length > 1 ? 20 : 11);
    },

    // Fill each row with as many entries as fit
    legendLayout: function (series, width) {
        const L = this.LEGEND;
        const room = width - 2 * L.padding;
        const labelX = L.line + L.gap;
        const entries = [];
        let x = 0, row = 0, rowWidth = 0;
        series.forEach(function (s) {
            const entryWidth = Math.min(room, labelX + Math.ceil(vega.textMetrics.width({ font: L.font, fontSize: L.fontSize }, s.key)) + 2);
            if (x > 0 && x + entryWidth > room) {
                x = 0;
                row++;
            }
            entries.push({ value: s.key, x: L.padding + x, y: L.padding + row * L.rowHeight, w: entryWidth,
                color: s.color, dash: s.dash || [1, 0], width: s.width || 1 });
            rowWidth = x + entryWidth;
            x = rowWidth + 2 * L.gap;
        });
        return {
            entries: entries,
            labelX: labelX,
            // JFreeChart shrinks and centers the box when all entries fit on one row
            centered: row === 0,
            width: row === 0 ? rowWidth + 2 * L.padding : width,
            height: entries.length ? (row + 1) * L.rowHeight + 2 * L.padding : 0
        };
    },

    legendMarks: function (layout) {
        const L = this.LEGEND;
        const middle = { field: 'y', offset: L.rowHeight / 2 };
        const opacity = [
            { test: "!length(data('legendSel_store')) || indexof(legendSel.s || [], datum.value) >= 0", value: 1 },
            { value: 0.35 }
        ];
        // The legend selection listens for clicks on these mark names
        const mark = function (type, name, enter, update) {
            return { type: type, name: 's_legend_' + name, from: { data: 'legendEntries' },
                encode: { enter: Object.assign({ cursor: { value: 'pointer' } }, enter), update: update || {} } };
        };
        return {
            type: 'group', name: 'legendBox', interactive: false,
            data: [{ name: 'legendEntries', values: layout.entries }],
            encode: { update: {
                x: { signal: layout.centered ? '(width - ' + layout.width + ') / 2' : 'width - ' + layout.width },
                y: { field: { group: 'height' }, offset: L.axisHeight },
                width: { value: layout.width }, height: { value: layout.height }, stroke: { value: 'black' }
            } },
            marks: [
                mark('rect', 'entries', { x: { field: 'x' }, y: { field: 'y' }, width: { field: 'w' }, height: { value: L.rowHeight }, fill: { value: 'transparent' } }),
                mark('rule', 'symbols', { x: { field: 'x' }, x2: { field: 'x', offset: L.line }, y: middle,
                    stroke: { field: 'color' }, strokeWidth: { field: 'width' }, strokeDash: { field: 'dash' } }, { opacity: opacity }),
                mark('text', 'labels', { x: { field: 'x', offset: layout.labelX }, y: middle, text: { field: 'value' }, baseline: { value: 'middle' },
                    limit: { signal: 'datum.w - ' + layout.labelX }, font: { value: L.font }, fontSize: { value: L.fontSize }, fill: { value: L.color } }, { opacity: opacity })
            ]
        };
    },

    buildSpec: function (data, width, height, forExport) {
        const me = this;
        const panels = me.visiblePanels(data);
        const L = me.LEGEND;
        const series = me.allSeries(panels);
        const legend = me.legendLayout(data.legend === false ? [] : series, me.legendBoxWidth(panels, width));
        const legendHeight = legend.height;
        const spec = {
            $schema: 'https://vega.github.io/schema/vega-lite/v6.json',
            background: 'white',
            padding: 5,
            config: {
                view: { stroke: '#808080' }
            }
        };
        let titleHeight = 0;
        if (forExport) {
            // Vega titles don't wrap, and a long one widens the whole chart
            const lines = me.wrap(data.title || '', Math.floor(width / 7.5));
            spec.title = { text: lines, fontSize: 11, anchor: 'middle', frame: 'bounds' };
            titleHeight = 15 * lines.length + 5;
        }

        // Keep a usable plot area when the legend is long
        const chartHeight = Math.max(height, legendHeight + 50 + 120 * panels.length);

        if (panels.length <= 1) {
            const panel = panels[0] || data.panels[0];
            return Object.assign(spec, me.panelSpec(panel, series, data, width, chartHeight + titleHeight, true, 0),
                    { autosize: { type: 'fit', contains: 'padding' } });
        }

        // Vega-Lite can't auto-fit concatenated panels, so reserve fixed room for axes and legends
        const panelHeight = (chartHeight - legendHeight - L.axisHeight - 18) / panels.length;
        return Object.assign(spec, {
            vconcat: panels.map(function (p, i) {
                return me.panelSpec(p, series, data, width - 75, panelHeight, i === panels.length - 1, i);
            }),
            spacing: 8,
            resolve: { scale: { color: 'shared' } }
        });
    },

    wrap: function (text, maxChars) {
        const lines = [];
        text.split('\n').forEach(function (para) {
            let line = '';
            para.split(' ').forEach(function (word) {
                while (word.length > maxChars) {
                    if (line) { lines.push(line); line = ''; }
                    lines.push(word.substring(0, maxChars));
                    word = word.substring(maxChars);
                }
                if (line && (line + ' ' + word).length > maxChars) { lines.push(line); line = word; }
                else line = line ? line + ' ' + word : word;
            });
            lines.push(line);
        });
        return lines;
    },

    panelSpec: function (p, allSeries, data, width, height, showXAxis, index) {
        const keys = allSeries.map(function (s) { return s.key; });
        const colors = allSeries.map(function (s) { return s.color; });
        const styles = new Map(p.series.map(function (s) { return [s.key, s]; }));
        const points = p.points.map(function (pt) {
            const style = styles.get(pt.s);
            return { s: pt.s, x: pt.x, y: pt.y, dash: style.dash || [1, 0], width: style.width || 1 };
        });
        const scale = p.yScale || 1;

        const x = {
            field: 'x', type: 'quantitative', title: showXAxis ? data.xLabel : null,
            scale: { domain: data.xDomain, nice: false, zero: false },
            axis: showXAxis
                    // At least one decimal place, and at most two
                    ? { grid: false, labelSeparation: 4, labelExpr: "format(datum.value, zoomXFormat || (round(datum.value * 100) % 10 ? ',.2f' : ',.1f'))" }
                    : { labels: false, ticks: false, title: null, grid: false }
        };
        const y = {
            field: 'y', type: 'quantitative', title: p.yLabel,
            scale: { domain: p.yDomain, nice: false, zero: false },
            axis: { grid: false, minExtent: 40, maxExtent: 40, labelExpr: "format(datum.value / " + scale + ", zoomYFormat" + index + ")" }
        };

        const layers = [];
        if (p.intervals.length) {
            const bounds = [];
            p.intervals.forEach(function (i) { bounds.push({ x: i.start }, { x: i.end }); });
            layers.push({
                data: { values: bounds },
                mark: { type: 'rule', color: 'black', strokeDash: [2, 4], strokeWidth: 1, clip: true },
                encoding: { x: { field: 'x', type: 'quantitative' } }
            });
        }
        layers.push({
            mark: { type: 'line', clip: true, interpolate: 'linear' },
            // The first panel owns the legend selection, and all panels use it
            params: index === 0 ? [{ name: 'legendSel', select: { type: 'point', fields: ['s'] }, bind: 'legend' }] : [],
            encoding: {
                x: x, y: y,
                color: { field: 's', type: 'nominal', title: null, scale: { domain: keys, range: colors }, sort: keys },
                strokeDash: { field: 'dash', type: 'nominal', scale: null },
                strokeWidth: { field: 'width', type: 'quantitative', scale: null },
                opacity: { condition: { param: 'legendSel', value: 1 }, value: 0.08 }
            }
        });
        if (p.rules.length) {
            layers.push({
                data: { values: p.rules },
                layer: [
                    { mark: { type: 'rule', clip: true }, encoding: { x: { field: 'x', type: 'quantitative' }, color: { field: 'color', type: 'nominal', scale: null } } },
                    { mark: { type: 'text', align: 'left', baseline: 'top', dx: 3, y: 2, fontSize: 10, clip: true },
                      encoding: { x: { field: 'x', type: 'quantitative' }, text: { field: 'label' }, color: { field: 'color', type: 'nominal', scale: null } } }
                ]
            });
        }
        // A label outside the plot would widen the whole chart
        const annotations = p.annotations.filter(function (a) { return a.x >= data.xDomain[0] && a.x <= data.xDomain[1]; });
        if (annotations.length) {
            const ann = annotations.map(function (a) { return { x: a.x, y: a.y, color: a.color, text: a.labels.join('\n'), lines: a.labels.length }; });
            layers.push({
                data: { values: ann },
                layer: [
                    // Black arrow points at the peak from the left, as in JFreeChart
                    { mark: { type: 'point', shape: 'triangle-right', filled: true, size: 60, xOffset: -8, color: 'black', opacity: 1, clip: true },
                      encoding: { x: { field: 'x', type: 'quantitative' }, y: { field: 'y', type: 'quantitative' } } },
                    // Extra lines grow downward, so start higher to keep the last line above the peak
                    { mark: { type: 'text', align: 'left', baseline: 'bottom', dx: -6, dy: { expr: '-4 - 11 * (datum.lines - 1)' },
                        fontSize: 10, lineHeight: 11, lineBreak: '\n', clip: false },
                      // Not clipped, so remove the labels of peaks outside the zoomed area
                      transform: [{ filter: 'inrange(datum.x, zoomX) && inrange(datum.y, zoomY' + index + ')' }],
                      encoding: { x: { field: 'x', type: 'quantitative' }, y: { field: 'y', type: 'quantitative' }, text: { field: 'text' }, color: { field: 'color', type: 'nominal', scale: null } } }
                ]
            });
        }

        return { width: width, height: height, data: { values: points }, layer: layers };
    },

    // One shared marker and tooltip per chart, instead of an SVG element for every data point
    addHover: function (host, plot, view, data) {
        const me = this;
        const panels = me.visiblePanels(data).map(function (p) {
            const series = new Map(p.series.map(function (s) { return [s.key, { info: s, points: [] }]; }));
            p.points.forEach(function (pt) { series.get(pt.s).points.push(pt); });
            series.forEach(function (s) { s.points.sort(function (a, b) { return a.x - b.x; }); });
            return Array.from(series.values());
        });
        if (!panels.length)
            return;

        const marker = document.createElement('div');
        marker.style.cssText = 'display: none; position: absolute; width: 8px; height: 8px; margin: -4px 0 0 -4px; border-radius: 50%; pointer-events: none';
        const tip = document.createElement('div');
        tip.style.cssText = 'display: none; position: absolute; z-index: 10; padding: 4px 8px; background: white; color: #333; border: 1px solid #aaa; font-size: 11px; white-space: pre; pointer-events: none';
        host.append(marker, tip);

        const yLabel = data.panels[0].yLabel.replace(/ (10\^\d+)?$/, '');
        const hide = function () { marker.style.display = tip.style.display = 'none'; };
        plot.addEventListener('pointerleave', hide);
        plot.addEventListener('pointermove', function (evt) {
            // A pressed button means a zoom drag
            const hit = evt.buttons ? null : me.nearestPoint(evt, plot, view, panels);
            if (!hit) {
                hide();
                return;
            }
            const hostRect = host.getBoundingClientRect();
            marker.style.left = (hit.clientX - hostRect.left) + 'px';
            marker.style.top = (hit.clientY - hostRect.top) + 'px';
            marker.style.background = hit.series.color;
            marker.style.display = 'block';

            tip.textContent = hit.series.key + '\n' + data.xLabel + ': ' + hit.point.x.toFixed(3) +
                    '\n' + yLabel + ': ' + hit.point.y.toLocaleString(undefined, { maximumFractionDigits: Math.abs(hit.point.y) < 100 ? 2 : 0 });
            tip.style.display = 'block';
            // Flip to the left of the point when there's no room on the right
            const left = hit.clientX - hostRect.left;
            tip.style.left = (left + 12 + tip.offsetWidth > hostRect.width ? Math.max(0, left - 12 - tip.offsetWidth) : left + 12) + 'px';
            tip.style.top = (hit.clientY - hostRect.top + 12) + 'px';
        });
    },

    // Drag a box to zoom in; the button goes back to the full ranges
    addZoom: function (host, plot, view, data) {
        const me = this;
        const panels = me.visiblePanels(data);
        if (!panels.length)
            return;

        const MIN_DRAG = 8;
        const box = document.createElement('div');
        box.style.cssText = 'display: none; position: absolute; box-sizing: border-box; background: rgba(70, 130, 180, 0.2); border: 1px solid steelblue; pointer-events: none';
        const hint = document.createElement('div');
        hint.textContent = 'Drag to zoom';
        hint.style.cssText = 'display: none; position: absolute; transform: translateX(-100%); color: #666; font-size: 11px; white-space: nowrap; pointer-events: none';
        const reset = document.createElement('button');
        // A plain button, because the chart can be inside the grid's form
        reset.type = 'button';
        reset.textContent = 'Reset zoom';
        reset.style.cssText = 'display: none; position: absolute; transform: translateX(-100%); padding: 1px 6px; white-space: nowrap; font-size: 11px; color: #333; background: white; border: 1px solid #aaa; border-radius: 3px; cursor: pointer';
        host.append(box, hint, reset);
        // A zoomed split chart can have an axis number that goes past the right edge
        plot.querySelector('svg').style.overflow = 'visible';

        let zoomed = false, drag = null, dragged = false;
        const area = function (i) { return me.plotArea(plot, view, i, panels.length); };
        const placeInCorner = function (el) {
            const hostRect = host.getBoundingClientRect(), a = area(0);
            el.style.left = (a.left + a.width - hostRect.left - 4) + 'px';
            el.style.top = (a.top - hostRect.top + 4) + 'px';
            el.style.display = 'block';
        };
        const findArea = function (evt) {
            for (let i = 0; i < panels.length; i++) {
                const a = area(i);
                if (evt.clientX >= a.left && evt.clientX <= a.left + a.width && evt.clientY >= a.top && evt.clientY <= a.top + a.height)
                    return Object.assign(a, { index: i });
            }
            return null;
        };
        // Pixel edges of the dragged box; an axis with almost no movement keeps its range
        const dragBox = function (evt) {
            const a = drag.area;
            const clamp = function (v, max) { return Math.min(Math.max(v, 0), max); };
            const x1 = clamp(drag.x - a.left, a.width), x2 = clamp(evt.clientX - a.left, a.width);
            const y1 = clamp(drag.y - a.top, a.height), y2 = clamp(evt.clientY - a.top, a.height);
            const useX = Math.abs(x2 - x1) >= MIN_DRAG, useY = Math.abs(y2 - y1) >= MIN_DRAG;
            return {
                useX: useX, useY: useY,
                left: useX ? Math.min(x1, x2) : 0, right: useX ? Math.max(x1, x2) : a.width,
                top: useY ? Math.min(y1, y2) : 0, bottom: useY ? Math.max(y1, y2) : a.height
            };
        };
        const endDrag = function () {
            drag = null;
            box.style.display = 'none';
            window.removeEventListener('pointermove', onMove);
            window.removeEventListener('pointerup', onUp);
            window.removeEventListener('pointercancel', endDrag);
        };

        const onMove = function (evt) {
            const b = dragBox(evt);
            if (!dragged && (b.useX || b.useY)) {
                dragged = true;
                hint.style.display = 'none';
            }
            if (dragged) {
                const hostRect = host.getBoundingClientRect();
                box.style.left = (drag.area.left + b.left - hostRect.left) + 'px';
                box.style.top = (drag.area.top + b.top - hostRect.top) + 'px';
                box.style.width = (b.right - b.left) + 'px';
                box.style.height = (b.bottom - b.top) + 'px';
                box.style.display = b.useX || b.useY ? 'block' : 'none';
            }
        };
        const onUp = function (evt) {
            const a = drag.area, b = dragBox(evt);
            endDrag();
            // Stop at 1/10,000 of the full range, where the axis numbers are no longer useful
            const isValid = function (range, full) { return range[1] - range[0] > (full[1] - full[0]) / 10000; };
            const xRange = [a.xScale.invert(b.left), a.xScale.invert(b.right)];
            const yRange = [a.yScale.invert(b.bottom), a.yScale.invert(b.top)];
            const panel = panels[a.index];
            const zoomX = b.useX && isValid(xRange, data.xDomain), zoomY = b.useY && isValid(yRange, panel.yDomain);
            if (zoomX)
                view.signal('zoomX', xRange).signal('zoomXFormat', me.zoomFormat(xRange, 1));
            if (zoomY)
                view.signal('zoomY' + a.index, yRange).signal('zoomYFormat' + a.index, me.zoomFormat(yRange, panel.yScale || 1));
            if (zoomX || zoomY) {
                zoomed = true;
                view.runAsync().then(function () { placeInCorner(reset); });
            }
        };

        plot.addEventListener('pointerenter', function (evt) {
            if (!zoomed && evt.pointerType !== 'touch')
                placeInCorner(hint);
        });
        plot.addEventListener('pointerleave', function () { hint.style.display = 'none'; });
        plot.addEventListener('pointerdown', function (evt) {
            endDrag();
            dragged = false;
            // Touch drags scroll the page
            const a = evt.button === 0 && evt.pointerType !== 'touch' ? findArea(evt) : null;
            if (!a)
                return;
            drag = { area: a, x: evt.clientX, y: evt.clientY };
            // The drag can end outside the chart
            window.addEventListener('pointermove', onMove);
            window.addEventListener('pointerup', onUp);
            window.addEventListener('pointercancel', endDrag);
        });
        // Stop text selection during a drag
        plot.addEventListener('mousedown', function (evt) {
            if (drag)
                evt.preventDefault();
        });
        // The click after a drag must not change the legend selection
        plot.addEventListener('click', function (evt) {
            if (dragged)
                evt.stopPropagation();
            dragged = false;
        }, true);

        reset.addEventListener('click', function () {
            zoomed = false;
            reset.style.display = 'none';
            view.signal('zoomX', data.xDomain).signal('zoomXFormat', null);
            panels.forEach(function (p, i) { view.signal('zoomY' + i, p.yDomain).signal('zoomYFormat' + i, me.yFormat(p)); });
            view.runAsync();
        });
    },

    // Enough digits to tell neighboring axis ticks apart
    zoomFormat: function (range, scale) {
        const step = (range[1] - range[0]) / scale / 10;
        const max = Math.max(Math.abs(range[0]), Math.abs(range[1])) / scale;
        if (max > 10000)
            return '.' + Math.max(3, Math.ceil(Math.log10(max / step))) + '~e';
        return ',.' + Math.max(max > 100 ? 0 : 1, Math.ceil(-Math.log10(step))) + 'f';
    },

    // Position on the page, size and scales of one panel's plot area
    plotArea: function (plot, view, index, panelCount) {
        const rect = plot.querySelector('svg').getBoundingClientRect();
        const origin = view.origin(), padding = view.padding();
        const prefix = panelCount > 1 ? 'concat_' + index + '_' : '';
        let left = rect.left + padding.left + origin[0], top = rect.top + padding.top + origin[1];
        if (prefix) {
            const group = view.scenegraph().root.items[0].items.find(function (m) { return m.name === prefix + 'group'; }).items[0];
            left += group.x;
            top += group.y;
        }
        const xScale = view.scale(prefix + 'x'), yScale = view.scale(prefix + 'y');
        return { left: left, top: top, width: xScale.range()[1], height: yScale.range()[0], xScale: xScale, yScale: yScale };
    },

    // Closest data point to the pointer, or null when none is within 30 pixels
    nearestPoint: function (evt, plot, view, panels) {
        const me = this;
        let best = null, bestDist = 30 * 30;

        panels.forEach(function (series, i) {
            const area = me.plotArea(plot, view, i, panels.length);
            const xScale = area.xScale, yScale = area.yScale;
            const px = evt.clientX - area.left, py = evt.clientY - area.top;
            if (px < 0 || px > area.width || py < 0 || py > area.height)
                return;

            // Ignore series that the legend selection has dimmed
            const selected = view.data('legendSel_store').map(function (d) { return d.values[0]; });
            const xLow = xScale.invert(px - 30), xHigh = xScale.invert(px + 30);
            series.forEach(function (s) {
                if (selected.length && selected.indexOf(s.info.key) < 0)
                    return;
                let lo = 0, hi = s.points.length;
                while (lo < hi) {
                    const mid = (lo + hi) >> 1;
                    if (s.points[mid].x < xLow) lo = mid + 1; else hi = mid;
                }
                for (; lo < s.points.length && s.points[lo].x <= xHigh; lo++) {
                    const x = xScale(s.points[lo].x), y = yScale(s.points[lo].y);
                    // Skip points outside the axes, where the line is clipped
                    if (x < 0 || x > area.width || y < 0 || y > area.height)
                        continue;
                    const dist = (x - px) * (x - px) + (y - py) * (y - py);
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = { series: s.info, point: s.points[lo], clientX: area.left + x, clientY: area.top + y };
                    }
                }
            });
        });
        return best;
    },

    // Exports use their own view, with the title and without any legend dimming
    exportView: function (data, width, height) {
        return new vega.View(this.parseChart(data, width, height, true), { renderer: 'none' }).runAsync();
    },

    addExportIcons: function (el, data, width, height) {
        const me = this;
        const fileName = (data.title || 'PanoramaPlot').replace(/[^\w.-]+/g, '_');
        LABKEY.targetedms.SVGChart.createExportIcon(el.id, 'fa-file-pdf-o', 'Export to PDF', 0, 300, function () {
            me.exportView(data, width, height).then(function (view) {
                return view.toSVG().then(function (svg) {
                    view.finalize();
                    LABKEY.vis.SVGConverter.convert(svg, LABKEY.vis.SVGConverter.FORMAT_PDF, fileName);
                });
            });
        });
        LABKEY.targetedms.SVGChart.createExportIcon(el.id, 'fa-file-image-o', 'Export to PNG', 1, 300, function () {
            me.exportView(data, width, height).then(function (view) {
                return view.toImageURL('png', 300 / 96).then(function (url) {
                    view.finalize();
                    const a = document.createElement('a');
                    a.href = url;
                    a.download = fileName + '.png';
                    a.click();
                });
            });
        });
    }
};
