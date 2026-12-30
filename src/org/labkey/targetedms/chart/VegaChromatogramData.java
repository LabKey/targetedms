package org.labkey.targetedms.chart;

import org.apache.commons.lang3.StringUtils;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Stroke;
import java.util.ArrayList;
import java.util.DoubleSummaryStatistics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// SPIKE: Vega-Lite chart data built from ChromatogramDataset without any JFreeChart objects
public class VegaChromatogramData
{
    // Same upper margins as ChromatogramChartMaker
    private static final double SMALL_MARGIN = 0.15;
    private static final double LARGE_MARGIN = 0.32;

    /** Builds the datasets and returns one chart with a panel for each dataset that has data */
    public static Map<String, Object> toMap(List<ChromatogramDataset> datasets, boolean legend)
    {
        return toMap(datasets, legend, "Retention Time", "Intensity");
    }

    public static Map<String, Object> toMap(List<ChromatogramDataset> datasets, boolean legend, String xLabel, String yLabel)
    {
        for (ChromatogramDataset ds : datasets)
        {
            ds.setPlainMode(true);
            ds.build();
        }

        List<ChromatogramDataset> shown = datasets.stream().filter(ds -> ds.getSeriesCount() > 0).toList();
        if (shown.isEmpty())
            shown = List.of(datasets.get(datasets.size() - 1));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", "ChromatogramDataset");
        result.put("title", shown.get(shown.size() - 1).getChartTitle());
        result.put("legend", legend);
        result.put("xLabel", xLabel);
        result.put("xDomain", xDomain(shown));
        result.put("panels", shown.stream().map(ds -> panel(ds, yLabel)).toList());
        return result;
    }

    /** Display range if known, else the range of all the data with 5% margins, as in a JFreeChart NumberAxis */
    private static List<Double> xDomain(List<ChromatogramDataset> datasets)
    {
        ChromatogramDataset first = datasets.get(0);
        if (first.getMinDisplayRetentionTime() != null && first.getMaxDisplayRetentionTime() != null)
            return List.of(first.getMinDisplayRetentionTime(), Math.max(first.getMaxDisplayRetentionTime(), 1.0));

        DoubleSummaryStatistics x = datasets.stream()
                .filter(ds -> ds.getPlainSeries() != null)
                .flatMap(ds -> ds.getPlainSeries().stream())
                .flatMap(ps -> ps.points.stream())
                .mapToDouble(pt -> pt[0])
                .summaryStatistics();
        if (x.getCount() == 0)
            return List.of(0.0, 1.0);

        double range = x.getMax() - x.getMin();
        // Show at least one minute
        double expand = Math.max(0, (1.0 - range) / 2);
        double lower = x.getMin() - expand;
        double upper = x.getMax() + expand;
        if (lower < 0)
        {
            upper -= lower;
            lower = 0;
        }
        return List.of(Math.max(0, lower - range * 0.05), upper + range * 0.05);
    }

    private static Map<String, Object> panel(ChromatogramDataset ds, String yLabel)
    {
        List<ChromatogramDataset.PlainSeries> plain = ds.getPlainSeries() == null ? List.of() : ds.getPlainSeries();

        List<Map<String, Object>> series = new ArrayList<>();
        List<Map<String, Object>> points = new ArrayList<>();
        double maxY = 0;
        for (int i = 0; i < plain.size(); i++)
        {
            ChromatogramDataset.PlainSeries ps = plain.get(i);
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("key", ps.key);
            info.put("color", hex(ds.getSeriesColor(i)));
            Stroke stroke = ds.getSeriesStroke(i);
            if (stroke instanceof BasicStroke bs)
            {
                info.put("width", bs.getLineWidth());
                if (bs.getDashArray() != null)
                {
                    List<Float> dash = new ArrayList<>();
                    for (float f : bs.getDashArray())
                        dash.add(f);
                    info.put("dash", dash);
                }
            }
            series.add(info);

            for (double[] pt : ps.points)
            {
                Map<String, Object> p = new LinkedHashMap<>(4);
                p.put("s", ps.key);
                p.put("x", pt[0]);
                p.put("y", pt[1]);
                points.add(p);
                maxY = Math.max(maxY, pt[1]);
            }
        }

        List<Map<String, Object>> intervals = new ArrayList<>();
        if (ds.getPeakStartTime() != null && ds.getPeakEndTime() != null)
            intervals.add(Map.of("start", ds.getPeakStartTime(), "end", ds.getPeakEndTime()));

        List<Map<String, Object>> rules = new ArrayList<>();
        List<Map<String, Object>> annotations = new ArrayList<>();
        boolean multiLine = false;
        for (ChromatogramDataset.ChartAnnotation a : ds.getChartAnnotations())
        {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("x", a.getRetentionTime());
            m.put("color", hex(a.getColor()));
            // MAX_VALUE intensity means a full-height marker (peptide ID RT)
            if (a.getIntensity() == Double.MAX_VALUE)
            {
                m.put("label", StringUtils.join(a.getLabels(), ","));
                rules.add(m);
            }
            else
            {
                m.put("y", a.getIntensity());
                m.put("labels", a.getLabels());
                annotations.add(m);
                multiLine |= a.getLabels().size() > 1;
            }
        }

        // Y axis: starts at zero, upper margin as in ChromatogramChartMaker
        double margin = multiLine ? LARGE_MARGIN : SMALL_MARGIN;
        // An empty chart shows 0 to 1, plus the margin
        double yTop = ds.getMaxDisplayIntensity() != null ? ds.getMaxDisplayIntensity() : (points.isEmpty() ? 1.0 : maxY);
        double yUpper = Math.max(yTop * (1 + margin), 1.0);

        int scale = ds.getIntensityScale();
        Map<String, Object> panel = new LinkedHashMap<>();
        panel.put("yLabel", yLabel + " " + (scale == 1 ? "" : (scale == 1000 ? "10^3" : "10^6")));
        panel.put("yDomain", List.of(0.0, yUpper));
        panel.put("yScale", scale);
        panel.put("series", series);
        panel.put("points", points);
        panel.put("intervals", intervals);
        panel.put("rules", rules);
        panel.put("annotations", annotations);
        return panel;
    }

    private static String hex(Color c)
    {
        return c == null ? "#000000" : String.format("#%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue());
    }
}
