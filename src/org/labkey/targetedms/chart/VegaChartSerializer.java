package org.labkey.targetedms.chart;

import org.jfree.chart.JFreeChart;
import org.jfree.chart.axis.ValueAxis;
import org.jfree.chart.plot.CombinedDomainXYPlot;
import org.jfree.chart.plot.IntervalMarker;
import org.jfree.chart.plot.Marker;
import org.jfree.chart.plot.ValueMarker;
import org.jfree.chart.plot.XYPlot;
import org.jfree.chart.renderer.xy.XYItemRenderer;
import org.jfree.data.xy.XYDataset;
import org.jfree.ui.Layer;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Paint;
import java.awt.Stroke;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// SPIKE: reads the built JFreeChart so both renderers draw identical data

public class VegaChartSerializer
{
    public static Map<String, Object> toMap(JFreeChart chart)
    {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("title", chart.getTitle() == null ? null : chart.getTitle().getText());

        XYPlot root = chart.getXYPlot();
        ValueAxis domainAxis = root.getDomainAxis();
        result.put("xLabel", domainAxis.getLabel());
        result.put("xDomain", List.of(domainAxis.getLowerBound(), domainAxis.getUpperBound()));

        List<XYPlot> plots = new ArrayList<>();
        if (root instanceof CombinedDomainXYPlot combined)
            plots.addAll((List<XYPlot>) combined.getSubplots());
        else
            plots.add(root);

        List<Map<String, Object>> panels = new ArrayList<>();
        for (XYPlot plot : plots)
            panels.add(panel(plot));
        result.put("panels", panels);
        return result;
    }

    private static Map<String, Object> panel(XYPlot plot)
    {
        Map<String, Object> panel = new LinkedHashMap<>();
        ValueAxis yAxis = plot.getRangeAxis();
        panel.put("yLabel", yAxis.getLabel());
        panel.put("yDomain", List.of(yAxis.getLowerBound(), yAxis.getUpperBound()));
        panel.put("yScale", intensityScale(yAxis.getLabel()));

        List<Map<String, Object>> series = new ArrayList<>();
        List<Map<String, Object>> points = new ArrayList<>();
        XYDataset dataset = plot.getDataset();
        XYItemRenderer renderer = plot.getRenderer();
        if (dataset != null)
        {
            for (int s = 0; s < dataset.getSeriesCount(); s++)
            {
                String key = String.valueOf(dataset.getSeriesKey(s));
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("key", key);
                info.put("color", hex(renderer.getSeriesPaint(s)));
                Stroke stroke = renderer.getSeriesStroke(s);
                if (stroke instanceof BasicStroke bs)
                {
                    info.put("width", bs.getLineWidth());
                    float[] dash = bs.getDashArray();
                    if (dash != null)
                    {
                        List<Float> d = new ArrayList<>();
                        for (float f : dash)
                            d.add(f);
                        info.put("dash", d);
                    }
                }
                series.add(info);

                // Long format: one row per point, which is what Vega-Lite expects
                for (int i = 0; i < dataset.getItemCount(s); i++)
                {
                    Map<String, Object> p = new LinkedHashMap<>(4);
                    p.put("s", key);
                    p.put("x", dataset.getXValue(s, i));
                    p.put("y", dataset.getYValue(s, i));
                    points.add(p);
                }
            }
        }
        panel.put("series", series);
        panel.put("points", points);

        List<Map<String, Object>> intervals = new ArrayList<>();
        List<Map<String, Object>> rules = new ArrayList<>();
        addMarkers(plot.getDomainMarkers(Layer.BACKGROUND), intervals, rules);
        addMarkers(plot.getDomainMarkers(Layer.FOREGROUND), intervals, rules);
        panel.put("intervals", intervals);
        panel.put("rules", rules);

        List<Map<String, Object>> annotations = new ArrayList<>();
        for (Object o : plot.getAnnotations())
        {
            if (o instanceof MultiLineXYPointerAnnotation a)
            {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("x", a.getX());
                m.put("y", a.getY());
                m.put("labels", a.getLabels());
                m.put("color", hex(a.getPaint()));
                annotations.add(m);
            }
        }
        panel.put("annotations", annotations);
        return panel;
    }

    private static void addMarkers(Collection<?> markers, List<Map<String, Object>> intervals, List<Map<String, Object>> rules)
    {
        if (markers == null)
            return;
        for (Object o : markers)
        {
            Map<String, Object> m = new LinkedHashMap<>();
            if (o instanceof IntervalMarker im)
            {
                m.put("start", im.getStartValue());
                m.put("end", im.getEndValue());
                intervals.add(m);
            }
            else if (o instanceof ValueMarker vm)
            {
                m.put("x", vm.getValue());
                m.put("label", ((Marker) vm).getLabel());
                m.put("color", hex(vm.getPaint()));
                rules.add(m);
            }
        }
    }

    // ChromatogramChartMaker appends the scale to the y label; tick values are divided by it
    private static int intensityScale(String label)
    {
        if (label == null)
            return 1;
        if (label.endsWith("10^6"))
            return 1_000_000;
        if (label.endsWith("10^3"))
            return 1_000;
        return 1;
    }

    private static String hex(Paint paint)
    {
        if (paint instanceof Color c)
            return String.format("#%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue());
        return "#000000";
    }
}
