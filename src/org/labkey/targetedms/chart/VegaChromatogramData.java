package org.labkey.targetedms.chart;

import org.apache.commons.lang3.StringUtils;
import org.labkey.api.data.Container;
import org.labkey.api.security.User;
import org.labkey.targetedms.parser.PrecursorChromInfo;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Stroke;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// SPIKE: Vega-Lite chart data built from ChromatogramDataset without any JFreeChart objects
public class VegaChromatogramData
{
    // Same upper margins as ChromatogramChartMaker
    private static final double SMALL_MARGIN = 0.15;
    private static final double LARGE_MARGIN = 0.32;

    public static Map<String, Object> forPrecursor(PrecursorChromInfo pChromInfo, boolean syncIntensity, boolean syncPrecursor,
                                                   boolean syncRt, User user, Container container)
    {
        ChromatogramDataset.PrecursorDataset ds = new ChromatogramDataset.PrecursorDataset(pChromInfo, syncIntensity, syncPrecursor, syncRt, user, container);
        ds.setPlainMode(true);
        ds.build();
        return toMap(ds);
    }

    private static Map<String, Object> toMap(ChromatogramDataset ds)
    {
        List<ChromatogramDataset.PlainSeries> plain = ds.getPlainSeries() == null ? List.of() : ds.getPlainSeries();

        List<Map<String, Object>> series = new ArrayList<>();
        List<Map<String, Object>> points = new ArrayList<>();
        double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = 0;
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
                minX = Math.min(minX, pt[0]);
                maxX = Math.max(maxX, pt[0]);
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
        double yTop = ds.getMaxDisplayIntensity() != null ? ds.getMaxDisplayIntensity() : maxY;
        double yUpper = Math.max(yTop * (1 + margin), 1.0);

        // X axis: display range if known, else data range with 5% margins
        double xLower, xUpper;
        if (ds.getMinDisplayRetentionTime() != null && ds.getMaxDisplayRetentionTime() != null)
        {
            xLower = ds.getMinDisplayRetentionTime();
            xUpper = Math.max(ds.getMaxDisplayRetentionTime(), 1.0);
        }
        else if (!points.isEmpty())
        {
            double pad = (maxX - minX) * 0.05;
            xLower = minX - pad;
            xUpper = maxX + pad;
        }
        else
        {
            xLower = 0;
            xUpper = 1;
        }

        int scale = ds.getIntensityScale();
        Map<String, Object> panel = new LinkedHashMap<>();
        panel.put("yLabel", "Intensity " + (scale == 1 ? "" : (scale == 1000 ? "10^3" : "10^6")));
        panel.put("yDomain", List.of(0.0, yUpper));
        panel.put("yScale", scale);
        panel.put("series", series);
        panel.put("points", points);
        panel.put("intervals", intervals);
        panel.put("rules", rules);
        panel.put("annotations", annotations);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", "ChromatogramDataset");
        result.put("title", ds.getChartTitle());
        result.put("xLabel", "Retention Time");
        result.put("xDomain", List.of(xLower, xUpper));
        result.put("panels", List.of(panel));
        return result;
    }

    private static String hex(Color c)
    {
        return c == null ? "#000000" : String.format("#%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue());
    }
}
