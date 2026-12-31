/*
 * Copyright (c) 2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */
// SPIKE: Vega-Lite chromatogram drawn next to the JFreeChart one for comparison
if (!LABKEY.targetedms) {
    LABKEY.targetedms = {};
}

LABKEY.targetedms.VegaChromatogram = {
    timings: [],
    // Per-element chart state, so a redraw can release the previous view
    charts: new WeakMap(),

    // Per-legend-element state: its charts and the selected series
    sharedLegends: new WeakMap(),

    // Charts that get the same legendElement share one legend there, and have none of their own
    render: function (chartUrl, targetElement, legendElement) {
        if (!targetElement)
            return;
        const me = this;
        me.dispose(targetElement);

        targetElement.innerText = 'Loading...';
        targetElement.classList.add('exportable-plot');

        const state = { disposed: false, legendElement: legendElement };
        me.charts.set(targetElement, state);

        // Fetch and draw only when the chart is close to the visible area
        state.observer = new IntersectionObserver(function (entries) {
            if (entries.some(function (e) { return e.isIntersecting; })) {
                state.observer.disconnect();
                me.load(chartUrl, targetElement, state);
            }
        }, { rootMargin: '400px' });
        state.observer.observe(targetElement);
    },

    dispose: function (targetElement) {
        const state = this.charts.get(targetElement);
        if (!state)
            return;
        state.disposed = true;
        state.observer.disconnect();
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
        };

        const t0 = performance.now();
        LABKEY.Ajax.request({
            url: chartUrl + '&format=vega' + (state.legendElement ? '&legend=false' : ''),
            failure: fail,
            success: function (xhr) {
                if (state.disposed)
                    return;
                try {
                    const t1 = performance.now();
                    const data = JSON.parse(xhr.responseText);
                    const points = data.panels.reduce(function (n, p) { return n + p.points.length; }, 0);
                    // Long traces make very large SVGs, so draw them on a canvas
                    const renderer = LABKEY.ActionURL.getParameter('vegaRenderer') || (points > 5000 ? 'canvas' : 'svg');
                    const runtime = me.parseChart(data, width, height, false);
                    const t2 = performance.now();

                    // Title is page text, so users can select and copy it
                    const title = document.createElement('div');
                    title.style.cssText = 'text-align: center; white-space: pre-line; word-break: break-word';
                    title.textContent = data.title || '';
                    const host = document.createElement('div');
                    host.style.position = 'relative';
                    targetElement.replaceChildren(title, host);

                    const plot = document.createElement('div');
                    host.appendChild(plot);
                    state.view = new vega.View(runtime, { renderer: renderer, container: plot });
                    state.view.runAsync().then(function () {
                        if (state.disposed)
                            return;
                        me.timings.push({ fetchMs: t1 - t0, compileMs: t2 - t1, renderMs: performance.now() - t2, points: points, renderer: renderer });
                        me.addHover(host, plot, state.view, data);
                        if (state.legendElement)
                            me.addToSharedLegend(state.legendElement, targetElement, state.view, me.allSeries(data.panels));
                        me.addExportIcons(targetElement, data, width, height);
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
        const yMax = (p.yDomain[1] - p.yDomain[0]) / scale;
        const yFmt = yMax > 10000 ? '.3~e' : (yMax > 100 ? ',.0f' : ',.1f');

        const x = {
            field: 'x', type: 'quantitative', title: showXAxis ? data.xLabel : null,
            scale: { domain: data.xDomain, nice: false, zero: false },
            axis: showXAxis
                    // At least one decimal place, and at most two
                    ? { grid: false, labelExpr: "format(datum.value, round(datum.value * 100) % 10 ? ',.2f' : ',.1f')" }
                    : { labels: false, ticks: false, title: null, grid: false }
        };
        const y = {
            field: 'y', type: 'quantitative', title: p.yLabel,
            scale: { domain: p.yDomain, nice: false, zero: false },
            axis: { grid: false, minExtent: 40, maxExtent: 40, labelExpr: "format(datum.value / " + scale + ", '" + yFmt + "')" }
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
            const hit = me.nearestPoint(evt, plot, view, panels);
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

    // Closest data point to the pointer, or null when none is within 30 pixels
    nearestPoint: function (evt, plot, view, panels) {
        const rect = plot.querySelector('svg, canvas').getBoundingClientRect();
        const origin = view.origin(), padding = view.padding();
        const rootMarks = view.scenegraph().root.items[0].items;
        let best = null, bestDist = 30 * 30;

        panels.forEach(function (series, i) {
            const prefix = panels.length > 1 ? 'concat_' + i + '_' : '';
            let left = rect.left + padding.left + origin[0], top = rect.top + padding.top + origin[1];
            if (prefix) {
                const group = rootMarks.find(function (m) { return m.name === prefix + 'group'; }).items[0];
                left += group.x;
                top += group.y;
            }
            const xScale = view.scale(prefix + 'x'), yScale = view.scale(prefix + 'y');
            const px = evt.clientX - left, py = evt.clientY - top;
            if (px < 0 || px > xScale.range()[1] || py < 0 || py > yScale.range()[0])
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
                    if (x < 0 || x > xScale.range()[1] || y < 0)
                        continue;
                    const dist = (x - px) * (x - px) + (y - py) * (y - py);
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = { series: s.info, point: s.points[lo], clientX: left + x, clientY: top + y };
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
    },

    // Call from the browser console after the page loads
    timingSummary: function () {
        const t = this.timings;
        const sum = function (f) { return t.reduce(function (n, r) { return n + r[f]; }, 0); };
        const net = function (fmt) {
            const e = performance.getEntriesByType('resource').filter(function (r) { return r.name.indexOf('format=' + fmt) > 0; });
            return { count: e.length, totalMs: Math.round(e.reduce(function (n, r) { return n + r.duration; }, 0)),
                     bytes: e.reduce(function (n, r) { return n + (r.transferSize || 0); }, 0) };
        };
        return {
            vegaCharts: t.length,
            vegaPoints: sum('points'),
            vegaCompileMs: Math.round(sum('compileMs')),
            vegaRenderMs: Math.round(sum('renderMs')),
            jfreeRequests: net('json'),
            vegaRequests: net('vega')
        };
    }
};
