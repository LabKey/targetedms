/*
 * Copyright (c) 2012-2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.labkey.targetedms.chart;

import org.jfree.chart.JFreeChart;
import org.labkey.api.data.Container;
import org.labkey.api.security.User;
import org.labkey.api.view.ViewContext;
import org.labkey.targetedms.parser.GeneralMoleculeChromInfo;
import org.labkey.targetedms.parser.GeneralTransition;
import org.labkey.targetedms.parser.PeptideGroup;
import org.labkey.targetedms.parser.PrecursorChromInfo;
import org.labkey.targetedms.parser.SampleFile;
import org.labkey.targetedms.parser.SampleFileChromInfo;
import org.labkey.targetedms.parser.Transition;
import org.labkey.targetedms.parser.TransitionChromInfo;

import java.util.List;

/**
 * User: vsharma
 * Date: 5/1/12
 * Time: 10:31 AM
 */
public class ChromatogramChartMakerFactory
{
    private boolean _syncIntensity;
    private boolean _syncRt;
    private boolean _splitGraph;
    private boolean _showOptimizationPeaks;
    private boolean _legend = true;
    private boolean _syncIntensityBasedOnPrecursor;

    public void setSyncIntensity(boolean syncIntensity)
    {
        _syncIntensity = syncIntensity;
    }

    public void setSyncRt(boolean syncRt)
    {
        _syncRt = syncRt;
    }

    public void setSplitGraph(boolean splitGraph)
    {
        _splitGraph = splitGraph;
    }

    public void setShowOptimizationPeaks(boolean showOptimizationPeaks)
    {
        _showOptimizationPeaks = showOptimizationPeaks;
    }

    public void setLegend(boolean legend)
    {
        _legend = legend;
    }

    public JFreeChart createTransitionChromChart(TransitionChromInfo tChromInfo, PrecursorChromInfo pChromInfo, User user, Container container)
    {
        return makeChart(createTransitionDatasets(tChromInfo, pChromInfo, user, container), true);
    }

    public List<ChromatogramDataset> createTransitionDatasets(TransitionChromInfo tChromInfo, PrecursorChromInfo pChromInfo, User user, Container container)
    {
        return List.of(new ChromatogramDataset.TransitionDataset(pChromInfo, tChromInfo, user, container));
    }

    public JFreeChart createMoleculeTransitionChromChart(TransitionChromInfo tChromInfo, PrecursorChromInfo pChromInfo, User user, Container container)
    {
        return makeChart(createMoleculeTransitionDatasets(tChromInfo, pChromInfo, user, container), true);
    }

    public List<ChromatogramDataset> createMoleculeTransitionDatasets(TransitionChromInfo tChromInfo, PrecursorChromInfo pChromInfo, User user, Container container)
    {
        return List.of(new ChromatogramDataset.MoleculeTransitionDataset(pChromInfo, tChromInfo, user, container));
    }

    public JFreeChart createPrecursorChromChart(PrecursorChromInfo pChromInfo, User user, Container container)
    {
        return makeChart(createPrecursorDatasets(pChromInfo, user, container), _legend);
    }

    private JFreeChart makeChart(List<ChromatogramDataset> datasets, boolean legend)
    {
        return datasets.size() == 1
                ? new ChromatogramChartMaker().make(datasets.get(0), legend)
                : new ChromatogramChartMaker().make(datasets.get(0), datasets.get(1), legend);
    }

    /** One dataset for a combined or optimization graph, or the precursor and product ion datasets for a split graph */
    public List<ChromatogramDataset> createPrecursorDatasets(PrecursorChromInfo pChromInfo, User user, Container container)
    {
        if (_showOptimizationPeaks)
        {
            // Split graph setting will be ignored if we are showing optimization peaks.
            return List.of(new ChromatogramDataset.PrecursorOptimizationPeakDataset(pChromInfo, _syncIntensity, _syncRt, user, container));
        }

        if (!_splitGraph)
        {
            return List.of(new ChromatogramDataset.PrecursorDataset(pChromInfo, _syncIntensity, _syncIntensityBasedOnPrecursor, _syncRt, user, container));
        }

        ChromatogramDataset.PrecursorDataset precursorIonDataset = new ChromatogramDataset.PrecursorSplitDataset(pChromInfo, _syncIntensity, _syncIntensityBasedOnPrecursor, _syncRt, user, container);
        ChromatogramDataset.PrecursorDataset productIonDataset = new ChromatogramDataset.ProductSplitDataset(pChromInfo, _syncIntensity, _syncIntensityBasedOnPrecursor, _syncRt, user, container) {
            @Override
            int getSeriesOffset()
            {
                return precursorIonDataset.getSeriesCount();
            }
        };
        return List.of(precursorIonDataset, productIonDataset);
    }

    public JFreeChart createMoleculePrecursorChromChart(PrecursorChromInfo pChromInfo, User user, Container container)
    {
        // The combined graph always shows its legend
        return makeChart(createMoleculePrecursorDatasets(pChromInfo, user, container), !_splitGraph || _legend);
    }

    /** One dataset for a combined graph, or the precursor and product ion datasets for a split graph */
    public List<ChromatogramDataset> createMoleculePrecursorDatasets(PrecursorChromInfo pChromInfo, User user, Container container)
    {
        if (!_splitGraph)
        {
            return List.of(new ChromatogramDataset.MoleculePrecursorDataset(pChromInfo, _syncIntensity, _syncIntensityBasedOnPrecursor, _syncRt, user, container));
        }

        ChromatogramDataset.PrecursorDataset precursorIonDataset = new ChromatogramDataset.MoleculePrecursorDataset(pChromInfo, _syncIntensity, _syncIntensityBasedOnPrecursor, _syncRt, user, container)
        {
            @Override
            Transition.Type getTransitionType()
            {
                return Transition.Type.PRECURSOR;
            }

            @Override
            <T extends GeneralTransition> boolean include(T transition)
            {
                return transition.isPrecursorIon();
            }
        };
        ChromatogramDataset.PrecursorDataset productIonDataset = new ChromatogramDataset.MoleculePrecursorDataset(pChromInfo, _syncIntensity, _syncIntensityBasedOnPrecursor, _syncRt, user, container)
        {
            @Override
            Transition.Type getTransitionType()
            {
                return Transition.Type.PRODUCT;
            }

            @Override
            <T extends GeneralTransition> boolean include(T transition)
            {
                return !transition.isPrecursorIon();
            }

            @Override
            int getSeriesOffset()
            {
                return precursorIonDataset.getSeriesCount();
            }
        };
        return List.of(precursorIonDataset, productIonDataset);
    }

    public JFreeChart createPeptideChromChart(GeneralMoleculeChromInfo pepChromInfo, User user, Container container)
    {
        return makeChart(createPeptideDatasets(pepChromInfo, user, container), _legend);
    }

    public List<ChromatogramDataset> createPeptideDatasets(GeneralMoleculeChromInfo pepChromInfo, User user, Container container)
    {
        return List.of(new ChromatogramDataset.PeptideDataset(pepChromInfo, _syncIntensity, _syncRt, user, container));
    }

    public JFreeChart createMoleculeChromChart(GeneralMoleculeChromInfo molChromInfo, User user, Container container)
    {
        return makeChart(createMoleculeDatasets(molChromInfo, user, container), _legend);
    }

    public List<ChromatogramDataset> createMoleculeDatasets(GeneralMoleculeChromInfo molChromInfo, User user, Container container)
    {
        return List.of(new ChromatogramDataset.MoleculeDataset(molChromInfo, _syncIntensity, _syncRt, user, container));
    }

    public JFreeChart createSampleFileChromChart(SampleFileChromInfo chromInfo, User user, Container container)
    {
        return new ChromatogramChartMaker().make(createSampleFileDatasets(chromInfo, user, container).get(0), false, "Time", "Value");
    }

    public List<ChromatogramDataset> createSampleFileDatasets(SampleFileChromInfo chromInfo, User user, Container container)
    {
        return List.of(new ChromatogramDataset.SampleFileDataset(chromInfo, user, container));
    }

    public JFreeChart createGroupChart(PeptideGroup group, SampleFile sampleFile, ViewContext context)
    {
        return makeChart(createGroupDatasets(group, sampleFile, context), false);
    }

    public List<ChromatogramDataset> createGroupDatasets(PeptideGroup group, SampleFile sampleFile, ViewContext context)
    {
        return List.of(new ChromatogramDataset.GroupDataset(group, sampleFile, context, _syncIntensity, _syncRt));
    }

    public void setSyncIntensityBasedOnPrecursor(boolean syncIntensityBasedOnPrecursor)
    {
        _syncIntensityBasedOnPrecursor = syncIntensityBasedOnPrecursor;
    }

    public boolean getSyncIntensityBasedOnPrecursor()
    {
        return _syncIntensityBasedOnPrecursor;
    }
}
