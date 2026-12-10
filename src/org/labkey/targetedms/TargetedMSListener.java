/*
 * Copyright (c) 2014-2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.labkey.targetedms;

import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.TableInfo;
import org.labkey.api.security.User;
import org.labkey.targetedms.parser.speclib.LibSpectrumReader;

/**
 * User: vsharma
 * Date: 8/22/2014
 * Time: 3:22 PM
 */
public class TargetedMSListener implements ContainerManager.ContainerListener
{
    @Override
    public void containerDeleted(Container c, User user)
    {
        // Delete any runs that might have failed to fully import and therefore won't have a wrapper experiment run.
        // See issue 34752
        TargetedMSManager.deleteIncludingExperimentWrapper(c, user);

        // Clean up QC annotations
        deleteForContainer(TargetedMSManager.getTableInfoQCAnnotation(), c);
        deleteForContainer(TargetedMSManager.getTableInfoQCAnnotationType(), c);

        // Clean up Guide Sets
        deleteForContainer(TargetedMSManager.getTableInfoGuideSet(), c);

        // Clean up any orphaned iRT scales
        TargetedMSManager.deleteiRTscales(c);

        // Clean up AutoQCPing
        deleteForContainer(TargetedMSManager.getTableInfoAutoQCPing(), c);

        //Clean up QC enabled metrics
        deleteForContainer(TargetedMSManager.getTableInfoQCEnabledMetrics(), c);

        // Clean up Metric Configurations
        deleteForContainer(TargetedMSManager.getTableInfoQCMetricConfiguration(), c);

        //Clean up Excluded Precursors
        deleteForContainer(TargetedMSManager.getTableInfoExcludedPrecursors(), c);

        LibSpectrumReader.clearLibCache(c);

        deleteForContainer(TargetedMSManager.getTableInfoQCEmailNotifications(), c);
        deleteForContainer(TargetedMSManager.getTableInfoInstrumentNickname(), c);

        deleteForContainer(TargetedMSManager.getTableInfoInstrumentUsagePayment(), c);
        deleteForContainer(TargetedMSManager.getTableInfoInstrumentSchedule(), c);
        deleteForContainer(TargetedMSManager.getTableInfoProjectPaymentMethod(), c);
        deleteForContainer(TargetedMSManager.getTableInfoProjectResearcher(), c);
        deleteForContainer(TargetedMSManager.getTableInfoMSProject(), c);
        deleteForContainer(TargetedMSManager.getTableInfoInstrumentRate(), c);
        deleteForContainer(TargetedMSManager.getTableInfoMSInstrument(), c);
        deleteForContainer(TargetedMSManager.getTableInfoPaymentMethod(), c);
        deleteForContainer(TargetedMSManager.getTableInfoRateType(), c);
    }

    private static void deleteForContainer(TableInfo table, Container c)
    {
        new SqlExecutor(TargetedMSManager.getSchema()).execute(new SQLFragment().DELETE_FROM().append(table).WHERE().unsafeAppend("Container = ?", c));
    }
}
