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

    render: function (chartUrl, targetElement) {
        if (!targetElement)
            return;
        const me = this;
        const params = new URL(chartUrl, window.location.origin).searchParams;
        const width = parseInt(params.get('chartWidth') || '400', 10);
        const height = parseInt(params.get('chartHeight') || '400', 10);
        const renderer = LABKEY.ActionURL.getParameter('vegaRenderer') || 'svg';

        targetElement.innerText = 'Loading...';
        if (targetElement.className.indexOf('exportable-plot') < 0)
            targetElement.className += ' exportable-plot';

        const t0 = performance.now();
        LABKEY.Ajax.request({
            url: chartUrl + '&format=vega',
            failure: function () { targetElement.innerText = 'Failed to load'; },
            success: function (xhr) {
                const t1 = performance.now();
                const data = JSON.parse(xhr.responseText);
                const spec = me.buildSpec(data, width, height);
                const runtime = vega.parse(vegaLite.compile(spec).spec);
                const t2 = performance.now();

                targetElement.innerHTML = '';
                const view = new vega.View(runtime, { renderer: renderer, container: targetElement, hover: true });
                view.runAsync().then(function () {
                    const t3 = performance.now();
                    const points = data.panels.reduce(function (n, p) { return n + p.points.length; }, 0);
                    me.timings.push({ fetchMs: t1 - t0, compileMs: t2 - t1, renderMs: t3 - t2, points: points, renderer: renderer });
                    me.addExportIcons(targetElement, view, data.title);
                });
            }
        });
    },

    buildSpec: function (data, width, height) {
        const me = this;
        const panels = data.panels.filter(function (p) { return p.series.length > 0; });
        const legendHeight = 20 * Math.ceil(panels[0] ? panels[0].series.length / 3 : 0);
        const panelHeight = Math.max(80, (height - 90 - legendHeight) / Math.max(1, panels.length));
        const specs = panels.map(function (p, i) {
            return me.panelSpec(p, data, width - 70, panelHeight, i === panels.length - 1);
        });

        const spec = {
            $schema: 'https://vega.github.io/schema/vega-lite/v6.json',
            // Vega titles don't wrap, and a long one widens the whole chart
            title: { text: me.wrap(data.title || '', Math.floor(width / 7)), fontSize: 12 },
            background: 'white',
            config: { view: { stroke: '#999' }, legend: { orient: 'bottom', columns: 3, labelLimit: 160, symbolType: 'stroke' } }
        };
        if (specs.length === 1)
            return Object.assign(spec, specs[0]);
        // Split graph: precursor and product panels have different series
        return Object.assign(spec, { vconcat: specs, spacing: 4,
            resolve: { scale: { color: 'independent', strokeDash: 'independent', strokeWidth: 'independent' } } });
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

    panelSpec: function (p, data, width, height, showXAxis) {
        const keys = p.series.map(function (s) { return s.key; });
        const colors = p.series.map(function (s) { return s.color; });
        const dashes = p.series.map(function (s) { return s.dash ? s.dash : [1, 0]; });
        const widths = p.series.map(function (s) { return s.width || 1; });
        const scale = p.yScale || 1;
        const yMax = (p.yDomain[1] - p.yDomain[0]) / scale;
        const yFmt = yMax > 10000 ? '.3~e' : (yMax > 100 ? ',.0f' : ',.1f');
        // Prefix keeps selection names unique across vconcat panels
        const id = Math.random().toString(36).substring(2, 8);

        const x = {
            field: 'x', type: 'quantitative', title: showXAxis ? data.xLabel : null,
            scale: { domain: data.xDomain, nice: false, zero: false },
            axis: showXAxis ? { format: ',.2~f', grid: false } : { labels: false, ticks: false, title: null, grid: false }
        };
        const y = {
            field: 'y', type: 'quantitative', title: p.yLabel,
            scale: { domain: p.yDomain, nice: false, zero: false },
            axis: { grid: false, labelExpr: "format(datum.value / " + scale + ", '" + yFmt + "')" }
        };
        const legendSel = 'legend_' + id;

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
            params: [
                { name: 'zoom_' + id, select: { type: 'interval', encodings: ['x', 'y'] }, bind: 'scales' },
                { name: legendSel, select: { type: 'point', fields: ['s'] }, bind: 'legend' }
            ],
            encoding: {
                x: x, y: y,
                color: { field: 's', type: 'nominal', title: null, scale: { domain: keys, range: colors }, sort: keys },
                strokeDash: { field: 's', type: 'nominal', title: null, scale: { domain: keys, range: dashes }, sort: keys },
                strokeWidth: { field: 's', type: 'nominal', title: null, scale: { domain: keys, range: widths }, sort: keys, legend: null },
                opacity: { condition: { param: legendSel, value: 1 }, value: 0.08 }
            }
        });
        // Invisible points give per-point tooltips without changing the look
        layers.push({
            mark: { type: 'point', opacity: 0, size: 30, clip: true },
            encoding: {
                x: { field: 'x', type: 'quantitative' }, y: { field: 'y', type: 'quantitative' },
                tooltip: [
                    { field: 's', title: 'Series' },
                    { field: 'x', title: data.xLabel, format: ',.3f' },
                    { field: 'y', title: 'Intensity', format: ',.0f' }
                ]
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
        if (p.annotations.length) {
            const ann = p.annotations.map(function (a) { return { x: a.x, y: a.y, color: a.color, text: a.labels.join('\n') }; });
            layers.push({
                data: { values: ann },
                layer: [
                    // Arrow points at the peak from the left, as in JFreeChart
                    { mark: { type: 'point', shape: 'triangle-right', filled: true, size: 40, xOffset: -9, clip: true },
                      encoding: { x: { field: 'x', type: 'quantitative' }, y: { field: 'y', type: 'quantitative' }, color: { field: 'color', type: 'nominal', scale: null } } },
                    { mark: { type: 'text', align: 'left', baseline: 'bottom', dx: -6, dy: -10, fontSize: 10, lineBreak: '\n', clip: false },
                      encoding: { x: { field: 'x', type: 'quantitative' }, y: { field: 'y', type: 'quantitative' }, text: { field: 'text' }, color: { field: 'color', type: 'nominal', scale: null } } }
                ]
            });
        }

        return { width: width, height: height, data: { values: p.points }, layer: layers };
    },

    addExportIcons: function (el, view, title) {
        const fileName = (title || 'PanoramaPlot').replace(/[^\w.-]+/g, '_');
        LABKEY.targetedms.SVGChart.createExportIcon(el.id, 'fa-file-pdf-o', 'Export to PDF (Vega SVG via server)', 0, 300, function () {
            view.toSVG().then(function (svg) { LABKEY.vis.SVGConverter.convert(svg, LABKEY.vis.SVGConverter.FORMAT_PDF, fileName); });
        });
        LABKEY.targetedms.SVGChart.createExportIcon(el.id, 'fa-file-image-o', 'Export to PNG (browser, 300 DPI scale)', 1, 300, function () {
            view.toImageURL('png', 300 / 96).then(function (url) {
                const a = document.createElement('a');
                a.href = url;
                a.download = fileName + '.png';
                a.click();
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
