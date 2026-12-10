/*
 * Copyright (c) 2012-2026 LabKey Corporation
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

import lombok.Getter;
import lombok.Setter;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.fhcrc.cpas.exp.xml.ExperimentArchiveDocument;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.LongHashMap;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbSchemaType;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.data.dialect.StandardDialectStringHandler;
import org.labkey.api.data.statistics.MathStat;
import org.labkey.api.data.statistics.StatsService;
import org.labkey.api.exp.AbstractFileXarSource;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.XarContext;
import org.labkey.api.exp.XarFormatException;
import org.labkey.api.exp.XarSource;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.files.FileContentService;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.module.ModuleProperty;
import org.labkey.api.pipeline.LocalDirectory;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.pipeline.PipelineValidationException;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.DuplicateKeyException;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.InvalidKeyException;
import org.labkey.api.query.QueryDefinition;
import org.labkey.api.query.QueryException;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.query.QueryUpdateServiceException;
import org.labkey.api.query.SchemaKey;
import org.labkey.api.query.UserSchema;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.targetedms.ITargetedMSRun;
import org.labkey.api.targetedms.RepresentativeDataState;
import org.labkey.api.targetedms.RunRepresentativeDataState;
import org.labkey.api.targetedms.TargetedMSService;
import org.labkey.api.targetedms.model.SampleFileInfo;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewBackgroundInfo;
import org.labkey.targetedms.model.AutoQCPingData;
import org.labkey.targetedms.model.GuideSet;
import org.labkey.targetedms.model.GuideSetKey;
import org.labkey.targetedms.model.GuideSetStats;
import org.labkey.api.targetedms.model.QCMetricConfiguration;
import org.labkey.api.targetedms.model.QCMetricStatus;
import org.labkey.targetedms.model.InstrumentNickname;
import org.labkey.targetedms.model.QCTraceMetricValues;
import org.labkey.targetedms.model.RawMetricDataSet;
import org.labkey.targetedms.model.passport.IKeyword;
import org.labkey.targetedms.outliers.OutlierGenerator;
import org.labkey.targetedms.parser.Chromatogram;
import org.labkey.targetedms.parser.GeneralMolecule;
import org.labkey.targetedms.parser.Replicate;
import org.labkey.targetedms.parser.SampleFile;
import org.labkey.targetedms.parser.SampleFileChromInfo;
import org.labkey.targetedms.parser.TransitionSettings;
import org.labkey.targetedms.parser.skyaudit.AuditLogException;
import org.labkey.targetedms.pipeline.TargetedMSImportPipelineJob;
import org.labkey.targetedms.query.GuideSetTable;
import org.labkey.targetedms.query.ModificationManager;
import org.labkey.targetedms.query.PeptideManager;
import org.labkey.targetedms.query.PrecursorManager;
import org.labkey.targetedms.query.RepresentativeStateManager;
import org.labkey.vfs.FileLike;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.labkey.api.targetedms.TargetedMSService.FOLDER_TYPE_PROP_NAME;
import static org.labkey.api.targetedms.TargetedMSService.FolderType.Library;
import static org.labkey.api.targetedms.TargetedMSService.FolderType.LibraryProtein;
import static org.labkey.targetedms.TargetedMSSchema.TABLE_INSTRUMENT_NICKNAME;

public class TargetedMSManager
{
    private static final TargetedMSManager _instance = new TargetedMSManager();

    private static final Logger _log = LogHelper.getLogger(TargetedMSManager.class, "Panorama utility and DB querying code");

    private TargetedMSManager()
    {
        // prevent external construction with a private default constructor
    }

    /**
     * A cache to make it faster to render QC folders. A number of API calls come from the
     * client rendering the overview, all of which need to know the enabled configs.
     */
    private static final Cache<Container, List<QCMetricConfiguration>> _metricCache = CacheManager.getBlockingCache(Container.class, 1000, TimeUnit.HOURS.toMillis(1), "Enabled QC metric configs",
            (_, argument) ->
            {
                if (!(argument instanceof TargetedMSSchema schema))
                {
                    throw new IllegalArgumentException("Argument must be a TargetedMSSchema but was " + argument);
                }

                if (getFolderType(schema.getContainer()) != TargetedMSService.FolderType.QC)
                {
                    return Collections.emptyList();
                }

                try
                {
                    TableInfo metricsTable = schema.getTableOrThrow("qcMetricsConfig", null);
                    List<QCMetricConfiguration> metrics = new TableSelector(metricsTable, null, new Sort(FieldKey.fromParts("Name"))).getArrayList(QCMetricConfiguration.class);

                    OutlierGenerator.get().cachePrecursorMetricValues(schema, metrics);

                    // Identify which precursor-scoped metrics have any cached data in this container
                    SQLFragment sql = new SQLFragment("SELECT DISTINCT MetricId FROM (");
                    sql.append(OutlierGenerator.get().getRawMetricSql(schema, metrics));
                    sql.append(") y WHERE MetricValue IS NOT NULL");
                    Set<Integer> cachedMetricIds = new HashSet<>(new SqlSelector(getSchema(), sql).getCollection(Integer.class));

                    for (QCMetricConfiguration metric : metrics)
                    {
                        if (!cachedMetricIds.contains(metric.getId()))
                        {
                            metric.setStatus(QCMetricStatus.NoData);
                        }
                        else if (metric.getStatus() == null)
                        {
                            metric.setStatus(QCMetricStatus.DEFAULT);
                        }
                    }
                    // Ensure we get a case-insensitive sort regardless of DB collation
                    Collections.sort(metrics);
                    return Collections.unmodifiableList(metrics);
                }
                catch (RuntimeException e)
                {
                    throw new PanoramaBadDataException("Failed to calculate metric values. Double-check the metric configurations and the backing queries. " + (e.getMessage() == null ? "" : e.getMessage()), e);
                }
            });

    public static TargetedMSManager get()
    {
        return _instance;
    }

    public static List<SampleFileChromInfo> getSampleFileChromInfos(SampleFile sampleFile)
    {
        return new TableSelector(getTableInfoSampleFileChromInfo(), new SimpleFilter(FieldKey.fromParts("SampleFileId"), sampleFile.getId()), new Sort("TextId")).getArrayList(SampleFileChromInfo.class);
    }

    public static SampleFileChromInfo getSampleFileChromInfo(int id, Container c)
    {
        return new TableSelector(getTableInfoSampleFileChromInfo(), new SimpleFilter(FieldKey.fromParts("Id"), id).addCondition(FieldKey.fromParts("Container"), c), null).getObject(SampleFileChromInfo.class);
    }

    public static TableInfo getTableInfoRateType()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_RATE_TYPE);
    }

    public static TableInfo getTableInfoInstrumentRate()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_INSTRUMENT_RATE);
    }

    public String getSchemaName()
    {
        return TargetedMSSchema.SCHEMA_NAME;
    }

    public static DbSchema getSchema()
    {
        return DbSchema.get(TargetedMSSchema.SCHEMA_NAME, DbSchemaType.Module);
    }

    public static SqlDialect getSqlDialect()
    {
        return getSchema().getSqlDialect();
    }

    public static TableInfo getTableInfoRuns()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_RUNS);
    }

    public static TableInfo getTableInfoTransInstrumentSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION_INSTRUMENT_SETTINGS);
    }

    public static TableInfo getTableInfoPredictor()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PREDICTOR);
    }

    public static TableInfo getTableInfoPredictorSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PREDICTOR_SETTINGS);
    }

    public static TableInfo getTableInfoReplicate()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_REPLICATE);
    }

    public static TableInfo getTableInfoSampleFile()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_SAMPLE_FILE);
    }

    public static TableInfo getTableInfoReplicateAnnotation()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_REPLICATE_ANNOTATION);
    }

    public static TableInfo getTableInfoTransitionChromInfo()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION_CHROM_INFO);
    }

    public static TableInfo getTableInfoTransitionAreaRatio()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION_AREA_RATIO);
    }

    public static TableInfo getTableInfoPeptideGroup()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PEPTIDE_GROUP);
    }

    public static TableInfo getTableInfoPeptideGroupAnnotation()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PEPTIDE_GROUP_ANNOTATION);
    }

    public static TableInfo getTableInfoPeptide()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PEPTIDE);
    }

    public static TableInfo getTableInfoMolecule()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_MOLECULE);
    }

    public static TableInfo getTableInfoGeneralMoleculeAnnotation()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_GENERAL_MOLECULE_ANNOTATION);
    }

    public static TableInfo getTableInfoProtein()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PROTEIN);
    }

    public static TableInfo getTableInfoPrecursor()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PRECURSOR);
    }

    public static TableInfo getTableInfoPrecursorAnnotation()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PRECURSOR_ANNOTATION);
    }

    public static TableInfo getTableInfoPrecursorChromInfo()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PRECURSOR_CHROM_INFO);
    }

    public static TableInfo getTableInfoSampleFileChromInfo()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_SAMPLE_FILE_CHROM_INFO);
    }

    public static TableInfo getTableInfoPrecursorAreaRatio()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PRECURSOR_AREA_RATIO);
    }

    public static TableInfo getTableInfoPrecursorChromInfoAnnotation()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PRECURSOR_CHROM_INFO_ANNOTATION);
    }

    public static TableInfo getTableInfoTransitionChromInfoAnnotation()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION_CHROM_INFO_ANNOTATION);
    }

    public static TableInfo getTableInfoGeneralMoleculeChromInfo()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_GENERAL_MOLECULE_CHROM_INFO);
    }

    public static TableInfo getTableInfoPeptideAreaRatio()
    {
       return getSchema().getTable(TargetedMSSchema.TABLE_PEPTIDE_AREA_RATIO);
    }

    public static TableInfo getTableInfoInstrument()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_INSTRUMENT);
    }

    public static TableInfo getTableInfoIsotopeEnrichment()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_ISOTOPE_ENRICHMENT);
    }

    public static TableInfo getTableInfoIsolationScheme()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_ISOLATION_SCHEME);
    }

    public static TableInfo getTableInfoIsolationWindow()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_ISOLATION_WINDOW);
    }

    public static TableInfo getTableInfoRetentionTimePredictionSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_RETENTION_TIME_PREDICTION_SETTINGS);
    }

    public static TableInfo getTableInfoDriftTimePredictionSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_DRIFT_TIME_PREDICTION_SETTINGS);
    }

    public static TableInfo getTableInfoMeasuredDriftTime()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_MEASURED_DRIFT_TIME);
    }

    public static TableInfo getTableInfoTransitionPredictionSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION_PREDICITION_SETTINGS);
    }

    public static TableInfo getTableInfoTransitionFullScanSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION_FULL_SCAN_SETTINGS);
    }

    public static TableInfo getTableInfoTransition()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION);
    }

    public static TableInfo getTableInfoMoleculeTransition()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_MOLECULE_TRANSITION);
    }

    public static TableInfo getTableInfoTransitionLoss()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION_LOSS);
    }

    public static TableInfo getTableInfoModificationSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_MODIFICATION_SETTINGS);
    }

    public static TableInfo getTableInfoPeptideStructuralModification()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PEPTIDE_STRUCTURAL_MODIFICATION);
    }

    public static TableInfo getTableInfoPeptideIsotopeModification()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PEPTIDE_ISOTOPE_MODIFICATION);
    }

    public static TableInfo getTableInfoIsotopeLabel()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_ISOTOPE_LABEL);
    }

    public static TableInfo getTableInfoIsotopeModification()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_ISOTOPE_MODIFICATION);
    }

    public static TableInfo getTableInfoStructuralModification()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_STRUCTURAL_MODIFICATION);
    }

    public static TableInfo getTableInfoStructuralModLoss()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_STRUCTURAL_MOD_LOSS);
    }

    public static TableInfo getTableInfoRunIsotopeModification()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_RUN_ISOTOPE_MODIFICATION);
    }

    public static TableInfo getTableInfoRunEnzyme()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_RUN_ENZYME);
    }

    public static TableInfo getTableInfoRunStructuralModification()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_RUN_STRUCTURAL_MODIFICATION);
    }

    public static TableInfo getTableInfoTransitionAnnotation()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION_ANNOTATION);
    }

    public static TableInfo getTableInfoTransitionOptimization()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_TRANSITION_OPTIMIZATION);
    }

    public static TableInfo getTableInfoLibrarySettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_LIBRARY_SETTINGS);
    }

    public static TableInfo getTableInfoSpectrumLibrary()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_SPECTRUM_LIBRARY);
    }

    public static TableInfo getTableInfoEnzyme()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_ENZYME);
    }


    public static TableInfo getTableInfoQCEmailNotifications()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_QC_EMAIL_NOTIFICATIONS);
    }
    public static TableInfo getTableInfoAnnotationSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_ANNOTATION_SETTINGS);
    }

    public static TableInfo getTableInfoGroupComparisonSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_GROUP_COMPARISON_SETTINGS);
    }

    public static TableInfo getTableInfoFoldChange()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_FOLD_CHANGE);
    }

    public static TableInfo getTableInfoInstrumentNickname()
    {
        return getSchema().getTable(TABLE_INSTRUMENT_NICKNAME);
    }

    public static TableInfo getTableInfoiRTPeptide()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_IRT_PEPTIDE);
    }

    public static TableInfo getTableInfoiRTScale()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_IRT_SCALE);
    }

    public static TableInfo getTableInfoAutoQCPing()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_AUTOQC_PING);
    }

    public static TableInfo getTableInfoQCAnnotationType()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_QC_ANNOTATION_TYPE);
    }

    public static TableInfo getTableInfoQCAnnotation()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_QC_ANNOTATION);
    }
    public static TableInfo getTableInfoQuantificationSettings()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_QUANTIIFICATION_SETTINGS);
    }

    public static TableInfo getTableInfoCalibrationCurve()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_CALIBRATION_CURVE);
    }

    public static TableInfo getTableInfoQCMetricConfiguration()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_QC_METRIC_CONFIGURATION);
    }

    public static TableInfo getTableInfoQCMetricExclusion()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_QC_METRIC_EXCLUSION);
    }

    public static TableInfo getTableInfoGuideSet()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_GUIDE_SET);
    }

    public static TableInfo getTableInfoGeneralMolecule()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_GENERAL_MOLECULE);
    }

    public static TableInfo getTableInfoGeneralTransition()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_GENERAL_TRANSITION);
    }

    public static TableInfo getTableInfoGeneralPrecursor()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_GENERAL_PRECURSOR);
    }

    public static TableInfo getTableInfoMoleculePrecursor()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_MOLECULE_PRECURSOR);
    }

    public static TableInfo getTableInfoQCEnabledMetrics()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_QC_ENABLED_METRICS);
    }

    public static TableInfo getTableQCTraceMetricValues()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_QC_TRACE_METRIC_VALUES);
    }

    public static TableInfo getTableInfoQCMetricCache()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_QC_METRIC_CACHE);
    }

    public static TableInfo getTableInfoPTMPercentsGroupedPrepivotCache()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PTM_PERCENTS_GROUPED_PREPIVOT_CACHE);
    }

    public static TableInfo getTableInfoSkylineAuditLogEntry()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_SKYLINE_AUDITLOG_ENTRY);
    }

    public static TableInfo getTableInfoSkylineRunAuditLogEntry()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_SKYLINE_RUN_AUDITLOG_ENTRY);
    }

    /** View that's a CTE to pull in the RunId */
    public static TableInfo getTableInfoSkylineAuditLog()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_SKYLINE_AUDITLOG);
    }

    public static TableInfo getTableInfoSkylineAuditLogMessage()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_SKYLINE_AUDITLOG_MESSAGE);
    }

    public static TableInfo getTableInfoListDefinition()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_LIST_DEFINITION);
    }

    public static TableInfo getTableInfoListColumnDefinition()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_LIST_COLUMN_DEFINITION);
    }

    public static TableInfo getTableInfoListItem()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_LIST_ITEM);
    }

    public static TableInfo getTableInfoListItemValue()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_LIST_ITEM_VALUE);
    }

    public static TableInfo getTableInfoBibliospec()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_BIBLIOSPEC_LIB_INFO);
    }

    public static TableInfo getTableInfoHunterLib()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_HUNTER_LIB_INFO);
    }

    public static TableInfo getTableInfoNistLib()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_NIST_LIB_INFO);
    }

    public static TableInfo getTableInfoSpectrastLib()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_SPECTRAST_LIB_INFO);
    }

    public static TableInfo getTableInfoChromatogramLib()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_CHROMATOGRAM_LIB_INFO);
    }

    public static TableInfo getTableInfoExcludedPrecursors()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PEPTIDE_MOLECULE_PRECURSOR_EXCLUSION);
    }

    public static TableInfo getTableInfoMSProject()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_MS_PROJECT);
    }

    public static TableInfo getTableInfoMSInstrument()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_MS_INSTRUMENT);
    }

    public static TableInfo getTableInfoProjectResearcher()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PROJECT_RESEARCHER);
    }

    public static TableInfo getTableInfoPaymentMethod()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PAYMENT_METHOD);
    }

    public static TableInfo getTableInfoProjectPaymentMethod()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_PROJECT_PAYMENT_METHOD);
    }

    public static TableInfo getTableInfoInstrumentSchedule()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_INSTRUMENT_SCHEDULE);
    }

    public static TableInfo getTableInfoInstrumentUsagePayment()
    {
        return getSchema().getTable(TargetedMSSchema.TABLE_INSTRUMENT_USAGE_PAYMENT);
    }

    /** @return rowId for pipeline job that will perform the import asynchronously */
    public static Long addRunToQueue(ViewBackgroundInfo info,
                                        final Path path) throws XarFormatException, PipelineValidationException
    {
        String description = "Skyline document import - " + FileUtil.getFileName(path);
        XarContext xarContext = new XarContext(description, info.getContainer(), info.getUser());
        User user =  info.getUser();
        Container container = info.getContainer();

        // If an entry does not already exist for this data file in exp.data create it now.
		// This should happen only if a file was copied to the pipeline directory instead
		// of being uploaded via the files browser.
        ExpData expData = ExperimentService.get().getExpDataByURL(path, container);
        if(expData == null)
        {
            XarSource source = new AbstractFileXarSource("Wrap Targeted MS Run", container, user)
            {
                @Override
                public FileLike getLogFilePath()
                {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Path getRootPath()
                {
                    return path.getParent();
                }

                @Override
                public ExperimentArchiveDocument getDocument()
                {
                    throw new UnsupportedOperationException();
                }
            };

            expData = ExperimentService.get().createData(path.toUri(), source);
        }

        TargetedMSService.FolderType folderType = TargetedMSManager.getFolderType(container);
        // Default folder type or Experiment is not representative
        var representative = RunRepresentativeDataState.NotRepresentative;
        if (folderType == TargetedMSService.FolderType.Library)
            representative = RunRepresentativeDataState.Representative_Peptide;
        else if (folderType == TargetedMSService.FolderType.LibraryProtein)
            representative = RunRepresentativeDataState.Representative_Protein;

        SkylineDocImporter importer = new SkylineDocImporter(user, container, FileUtil.getFileName(path), expData, null, xarContext, representative, null, null);
        SkylineDocImporter.RunInfo runInfo = importer.prepareRun();
        PipeRoot root = PipelineService.get().findPipelineRoot(info.getContainer());
        if (root == null)
        {
            throw new IllegalStateException("Could not resolve PipeRoot for " + info.getContainer().getPath());
        }
        TargetedMSImportPipelineJob job = new TargetedMSImportPipelineJob(info, expData, runInfo, root, representative);
        PipelineService.get().queueJob(job);
        return PipelineService.get().getJobId(user, container, job.getJobGUID());
    }

    public static void ensureWrapped(TargetedMSRun run, User user, Long jobId) throws ExperimentException
    {
        ExpRun expRun;
        if (run.getExperimentRunLSID() != null)
        {
            expRun = ExperimentService.get().getExpRun(run.getExperimentRunLSID());
            if (expRun != null && expRun.getContainer().equals(run.getContainer()))
            {
                return;
            }
        }
        wrapRun(run, user, jobId);
    }

    private static void wrapRun(TargetedMSRun run, User user, Long jobId) throws ExperimentException
    {
        try (DbScope.Transaction transaction = ExperimentService.get().getSchema().getScope().ensureTransaction())
        {
            Container container = run.getContainer();

            // Make sure that we have a protocol in this folder
            String protocolPrefix = run.isZipFile() ? TargetedMSModule.IMPORT_SKYZIP_PROTOCOL_OBJECT_PREFIX :
                                                      TargetedMSModule.IMPORT_SKYDOC_PROTOCOL_OBJECT_PREFIX;

            Lsid lsid = new Lsid("Protocol.Folder-" + container.getRowId(), protocolPrefix);
            ExpProtocol protocol = ExperimentService.get().getExpProtocol(lsid.toString());
            if (protocol == null)
            {
                protocol = ExperimentService.get().createExpProtocol(container, ExpProtocol.ApplicationType.ProtocolApplication, "Skyline Document Import", lsid.toString());
                protocol.setMaxInputMaterialPerInstance(0);
                protocol = ExperimentService.get().insertSimpleProtocol(protocol, user);
            }

            ExpData expData = ExperimentService.get().getExpData(run.getDataId());

            ExpRun expRun = ExperimentService.get().createExperimentRun(container, run.getDescription());
            expRun.setProtocol(protocol);
            expRun.setJobId(jobId);
            expRun.setFilePathRootPath(FileContentService.get().getFileRootPath(container, FileContentService.ContentType.files));
            ViewBackgroundInfo info = new ViewBackgroundInfo(container, user, null);

            Map<ExpData, String> inputDatas = new HashMap<>();
            Map<ExpData, String> outputDatas = new HashMap<>();

            outputDatas.put(expData, "sky");

            ExpData expSkydData = null;
            if(run.getSkydDataId() != null)
            {
                expSkydData = ExperimentService.get().getExpData(run.getSkydDataId());
            }
            if(expSkydData != null)
            {
                outputDatas.put(expSkydData, "skyd");
            }

            ExpRun mostRecentExpRun = null;

            if (run.getDocumentGUID() != null)
            {
                TargetedMSRun mostRecentRun = getMostRecentRunRevision(run);
                if (mostRecentRun != null && mostRecentRun.getExperimentRunLSID() != null)
                {
                    mostRecentExpRun = ExperimentService.get().getExpRun(mostRecentRun.getExperimentRunLSID());
                }
            }

            expRun = ExperimentService.get().saveSimpleExperimentRun(expRun,
                                                                     Collections.emptyMap(),
                                                                     inputDatas,
                                                                     Collections.emptyMap(),
                                                                     outputDatas,
                                                                     Collections.emptyMap(),
                                                                     info, _log, false);

            run.setExperimentRunLSID(expRun.getLSID());
            TargetedMSManager.updateRun(run, user);

            if (mostRecentExpRun != null && mostRecentExpRun.getReplacedByRun() == null)
            {
                mostRecentExpRun.setReplacedByRun(expRun);
                try
                {
                    mostRecentExpRun.save(user);
                }
                catch (BatchValidationException e)
                {
                    throw new ExperimentException(e);
                }
            }

            transaction.commit();
        }
    }

    @NotNull
    public static Container getMostRecentPingChild(@NotNull User user, @NotNull Container c)
    {
        SQLFragment sql = new SQLFragment("SELECT Container FROM ");
        sql.append(getTableInfoAutoQCPing(), "p");
        ContainerFilter f = ContainerFilter.Type.CurrentAndSubfolders.create(c, user);
        sql.append(" WHERE ");
        sql.append(f.getSQLFragment(getSchema(), new SQLFragment("Container")));
        sql.append(" ORDER BY Modified DESC");

        String containerId = new SqlSelector(getSchema(), getSqlDialect().limitRows(sql, 1)).getObject(String.class);
        Container result = null;
        if (containerId != null)
        {
            result = ContainerManager.getForId(containerId);
        }
        return result == null ? c : result;
    }

    private static TargetedMSRun getMostRecentRunRevision(TargetedMSRun run)
    {
        SQLFragment sql = new SQLFragment("SELECT * FROM ");
        sql.append(getTableInfoRuns(), "r");
        sql.append(" WHERE DocumentGUID = ? AND Container = ? AND Id != ? ORDER BY Id DESC");
        sql.add(run.getDocumentGUID());
        sql.add(run.getContainer());
        sql.add(run.getId());
        SQLFragment limitedSQL = getSchema().getSqlDialect().limitRows(sql, 1);
        return new SqlSelector(getSchema(), limitedSQL).getObject(TargetedMSRun.class);
    }

    public static void deleteRun(Container container, User user, TargetedMSRun run)
    {
        deleteRuns(Arrays.asList(run.getRunId()), container, user, false);
        deleteiRTscales(container);
    }

    public static TargetedMSRun getRunByDataId(long dataId)
    {
        return getRunByDataId(dataId, null);
    }

    public static TargetedMSRun getRunByDataId(long dataId, Container c)
    {
        TargetedMSRun[] runs;
        if(c != null)
        {
            runs = getRuns("DataId = ? AND Deleted = ? AND Container = ?", dataId, Boolean.FALSE, c.getId());
        }
        else
        {
            runs = getRuns("DataId = ? AND Deleted = ?", dataId, Boolean.FALSE);
        }
        if(runs.length == 0)
        {
            return null;
        }
        if(runs.length == 1)
        {
            return runs[0];
        }
        throw new IllegalStateException("There is more than one non-deleted Targeted MS Run for dataId " + dataId);
    }

    public static TargetedMSRun getRunBySkydDataId(long skydDataId)
    {
        return getRunBySkydDataId(skydDataId, null);
    }

    public static TargetedMSRun getRunBySkydDataId(long skydDataId, Container c)
    {
        TargetedMSRun[] runs;
        if(c != null)
        {
            runs = getRuns("SkydDataId = ? AND Deleted = ? AND Container = ?", skydDataId, Boolean.FALSE, c.getId());
        }
        else
        {
            runs = getRuns("SkydDataId = ? AND Deleted = ?", skydDataId, Boolean.FALSE);
        }
        if(runs.length == 0)
        {
            return null;
        }
        if(runs.length == 1)
        {
            return runs[0];
        }
        throw new IllegalStateException("There is more than one non-deleted Targeted MS Run for skydDataId " + skydDataId);
    }


    public static TargetedMSRun getRunByLsid(String lsid, Container c)
    {
        TargetedMSRun[] runs = getRuns("experimentrunlsid = ? AND container = ?", lsid, c.getId());
        if(runs.length == 0)
        {
            return null;
        }
        if(runs.length == 1)
        {
            return runs[0];
        }
        throw new IllegalArgumentException("More than one TargetedMS runs found for LSID "+lsid);
    }

    public static boolean updateSkydDataId(ITargetedMSRun run, ExpData newSkydData, User user)
    {
        if (!(run instanceof TargetedMSRun targetedRun))
        {
            throw new IllegalArgumentException("Invalid run type. Expected TargetedMSRun but received " +
                    (run != null ? run.getClass().getName() : "null"));
        }
        if (newSkydData == null)
        {
            throw new IllegalArgumentException("Cannot update with null newSkydData. A valid ExpData object is required");
        }

        ExpRun expRun = ExperimentService.get().getExpRun(targetedRun.getExperimentRunLSID());
        if (expRun == null) return false;

        if (!Objects.equals(newSkydData.getRunId(), expRun.getRowId())) return false;

        targetedRun.setSkydDataId(newSkydData.getRowId());
        TargetedMSManager.updateRun(targetedRun, user);
        return true;
    }

    public static List<Long> getRunIdsByInstrument(String serialNumber)
    {
        SQLFragment sql = new SQLFragment("SELECT DISTINCT r.Id FROM ");
        sql.append(getTableInfoReplicate(), "rep");
        sql.append(", ");
        sql.append(getTableInfoSampleFile(), "sf");
        sql.append(", ");
        sql.append(getTableInfoRuns(), "r");
        sql.append(" WHERE rep.Id = sf.ReplicateId AND rep.RunId = r.Id AND sf.instrumentSerialNumber = ? ");
        sql.add(serialNumber);
        return new SqlSelector(getSchema(), sql).getArrayList(Long.class);
    }

    @NotNull
    private static TargetedMSRun[] getRuns(String whereClause, Object... params)
    {
        SQLFragment sql = new SQLFragment("SELECT * FROM ");
        sql.append(getTableInfoRuns(), "r");
        sql.append(" WHERE ");
        sql.append(whereClause);
        sql.addAll(params);
        return new SqlSelector(getSchema(), sql).getArray(TargetedMSRun.class);
    }

    @Nullable
    public static TargetedMSRun getRun(long runId)
    {
        TargetedMSRun[] runs = getRuns("Id = ? AND deleted = ?", runId, false);

        if (runs.length == 1)
        {
            return runs[0];
        }

        return null;
    }

    public static TargetedMSRun[] getRunsInContainer(Container container)
    {
        return getRuns("Container=? AND StatusId=? AND deleted=?",
                container.getId(), SkylineDocImporter.STATUS_SUCCESS, Boolean.FALSE);
    }

    public static TargetedMSRun[] getAllNonDeletedRuns()
    {
        return getRuns("StatusId=? AND deleted=?",
                SkylineDocImporter.STATUS_SUCCESS, Boolean.FALSE);
    }

    @Nullable
    public static TargetedMSRun getRunByFileName(String fileName, Container container)
    {
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("Container"), container.getId());
        filter.addCondition(FieldKey.fromParts("FileName"), fileName);
        List<TargetedMSRun> matches = new TableSelector(TargetedMSManager.getTableInfoRuns(), filter, null).getArrayList(TargetedMSRun.class);
        if (matches.size() == 1)
        {
            return matches.getFirst();
        }
        return null;
    }

    public static void markRunsNotRepresentative(Container container, RunRepresentativeDataState representativeState)
    {
        Collection<Long> representativeRunIds = Collections.emptyList();

        if(representativeState == RunRepresentativeDataState.Representative_Protein)
        {
            representativeRunIds = getProteinRepresentativeRunIds(container);
        }
        else if(representativeState == RunRepresentativeDataState.Representative_Peptide)
        {
            representativeRunIds = getPeptideRepresentativeRunIds(container);
        }

        if (representativeRunIds.isEmpty())
        {
            return;
        }

        SQLFragment updateSql = new SQLFragment();
        updateSql.append("UPDATE ").append(TargetedMSManager.getTableInfoRuns());
        updateSql.append(" SET RepresentativeDataState = ?");
        updateSql.add(RunRepresentativeDataState.NotRepresentative.ordinal());
        updateSql.append(" WHERE Container = ?");
        updateSql.add(container);
        updateSql.append(" AND RepresentativeDataState = ? ");
        updateSql.add(representativeState.ordinal());
        // Issue 40407. Change the representative state only for documents that have already successfully imported.
        // If multiple documents were queued for import in this folder, there will be rows in targetedms.runs
        // for the documents not yet imported.
        updateSql.append(" AND StatusId = ? ");
        updateSql.add(SkylineDocImporter.STATUS_SUCCESS);
        updateSql.append(" AND ").appendNotInClause("Id", representativeRunIds, getSqlDialect());

        new SqlExecutor(TargetedMSManager.getSchema()).execute(updateSql);
    }

    public static List<Long> getCurrentRepresentativeRunIds(Container container)
    {
        List<Long> representativeRunIds = null;
        if(getFolderType(container) == TargetedMSService.FolderType.LibraryProtein)
        {
            representativeRunIds = getCurrentProteinRepresentativeRunIds(container);
        }
        else if(getFolderType(container) == TargetedMSService.FolderType.Library)
        {
            representativeRunIds = getCurrentPeptideRepresentativeRunIds(container);
        }

        return representativeRunIds != null ? representativeRunIds : Collections.emptyList();
    }

    private static List<Long> getCurrentProteinRepresentativeRunIds(Container container)
    {
        return getProteinRepresentativeRunIds(container, RepresentativeDataState.Representative.ordinal());
    }

    private static List<Long> getProteinRepresentativeRunIds(Container container)
    {
        return getProteinRepresentativeRunIds(container, RepresentativeDataState.Representative.ordinal(),
                                                         RepresentativeDataState.Deprecated.ordinal(),
                                                         RepresentativeDataState.Conflicted.ordinal());
    }

    private static List<Long> getProteinRepresentativeRunIds(Container container, int... stateArray)
    {
        SQLFragment reprRunIdSql = new SQLFragment();
        reprRunIdSql.append("SELECT DISTINCT (RunId) FROM ");
        reprRunIdSql.append(TargetedMSManager.getTableInfoPeptideGroup(), "pepgrp");
        reprRunIdSql.append(", ");
        reprRunIdSql.append(TargetedMSManager.getTableInfoRuns(), "runs");

        reprRunIdSql.append(" WHERE pepgrp.RepresentativeDataState").appendInClause(Arrays.stream(stateArray).boxed().toList(), getSqlDialect());
        reprRunIdSql.append(" AND runs.Container = ?");
        reprRunIdSql.add(container);
        reprRunIdSql.append(" AND runs.Id = pepgrp.RunId");

        return new SqlSelector(TargetedMSManager.getSchema(), reprRunIdSql).getArrayList(Long.class);
    }

    private static List<Long> getCurrentPeptideRepresentativeRunIds(Container container)
    {
        return getPeptideRepresentativeRunIds(container, RepresentativeDataState.Representative.ordinal());
    }

    private static List<Long> getPeptideRepresentativeRunIds(Container container)
    {
        return getPeptideRepresentativeRunIds(container, RepresentativeDataState.Representative.ordinal(),
                                                         RepresentativeDataState.Deprecated.ordinal(),
                                                         RepresentativeDataState.Conflicted.ordinal());
    }

    private static List<Long> getPeptideRepresentativeRunIds(Container container, int... stateArray)
    {
        // Get a list of runIds that have proteins that are either representative, deprecated or conflicted.
        SQLFragment reprRunIdSql = new SQLFragment();
        reprRunIdSql.append("SELECT DISTINCT (pepgrp.RunId) FROM ");
        reprRunIdSql.append(TargetedMSManager.getTableInfoGeneralPrecursor(), "gp");
        reprRunIdSql.append(", ");
        reprRunIdSql.append(TargetedMSManager.getTableInfoGeneralMolecule(), "gm");
        reprRunIdSql.append(", ");
        reprRunIdSql.append(TargetedMSManager.getTableInfoPeptideGroup(), "pepgrp");
        reprRunIdSql.append(", ");
        reprRunIdSql.append(TargetedMSManager.getTableInfoRuns(), "runs");

        reprRunIdSql.append(" WHERE gp.RepresentativeDataState").appendInClause(Arrays.stream(stateArray).boxed().toList(), getSqlDialect());
        reprRunIdSql.append(" AND gp.GeneralMoleculeId = gm.Id");
        reprRunIdSql.append(" AND gm.PeptideGroupId = pepgrp.Id");
        reprRunIdSql.append(" AND Container = ?");
        reprRunIdSql.add(container);
        reprRunIdSql.append(" AND runs.Id = pepgrp.RunId");

        return new SqlSelector(TargetedMSManager.getSchema(), reprRunIdSql).getArrayList(Long.class);
    }

    public static void updateRun(TargetedMSRun run, User user)
    {
        Table.update(user, getTableInfoRuns(), run, run.getRunId());
    }

    /** Delete all of the TargetedMS runs in the container, including their experiment run wrappers */
    public static void deleteIncludingExperimentWrapper(Container c, User user)
    {
        SQLFragment sql = new SQLFragment()
                .SELECT().unsafeAppend("Id")
                .FROM().append(getTableInfoRuns())
                .WHERE().unsafeAppend("Container = ?", c);
        List<Long> runIds = new SqlSelector(getSchema(), sql).getArrayList(Long.class);

        if (runIds.isEmpty())
            return;

        // Save these to delete after we've deleted the runs
        List<ExpRun> experimentRunsToDelete = new ArrayList<>();

        for (Long runId : runIds)
        {
            TargetedMSRun run = getRun(runId);
            if (run != null && run.getDataId() != null)
            {
                ExpData data = ExperimentService.get().getExpData(run.getDataId());
                if (data != null)
                {
                    ExpRun expRun = data.getRun();
                    if (expRun != null)
                    {
                        experimentRunsToDelete.add(expRun);
                    }
                }
            }
        }

        deleteRuns(runIds, c, user, true);

        for (ExpRun run : experimentRunsToDelete)
        {
            run.delete(user);
        }
    }

    public InstrumentNickname getNickname(long id, User user)
    {
        InstrumentNickname name = new TableSelector(getTableInfoInstrumentNickname()).getObject(id, InstrumentNickname.class);
        if (name == null || !name.getContainer().hasPermission(user, ReadPermission.class))
        {
            throw new NotFoundException();
        }
        return name;
    }

    private record NicknameKey(String serialNumber, String model) {}

    /** @return the matches in order of closest to furthest match, injecting a virtual option if the list is empty */
    public List<InstrumentNickname> getNickname(String name, TargetedMSSchema schema)
    {
        TableInfo info = schema.getTableOrThrow(TABLE_INSTRUMENT_NICKNAME, new ContainerFilter.CurrentPlusProjectAndShared(schema.getContainer(), schema.getUser()));
        List<InstrumentNickname> matches = new TableSelector(info, new SimpleFilter(FieldKey.fromParts("Nickname"), name), null).getArrayList(InstrumentNickname.class);

        Map<NicknameKey, InstrumentNickname> dedupeAcrossContainers = new HashMap<>();
        // Closest is from the current container
        addNameMatch(dedupeAcrossContainers, matches, schema.getContainer());
        // Next closest is from the project
        @Nullable Container project = schema.getContainer().getProject();
        if (project != null && !project.equals(schema.getContainer()))
        {
            addNameMatch(dedupeAcrossContainers, matches, schema.getContainer().getProject());
        }
        Container shared = ContainerManager.getSharedContainer();
        // Furthest is from /Shared
        if (!schema.getContainer().equals(shared))
        {
            addNameMatch(dedupeAcrossContainers, matches, shared);
        }

        List<InstrumentNickname> result = new ArrayList<>(dedupeAcrossContainers.values());

        if (matches.isEmpty())
        {
            String sql = "SELECT DISTINCT InstrumentNickname, " +
                    "InstrumentId.Model AS Model, " +
                    "InstrumentSerialNumber AS SerialNumber " +
                    "FROM targetedms.SampleFile WHERE InstrumentNickname = " +
                    new StandardDialectStringHandler().quoteStringLiteral(name) +
                    " ORDER By InstrumentNickname, InstrumentId.Model, InstrumentSerialNumber";
            SqlSelector selector = QueryService.get().getSelectBuilder(schema, sql).buildSqlSelector();
            result = selector.getArrayList(InstrumentNickname.class);
            Container targetContainer;
            if (shared.hasPermission(schema.getUser(), UpdatePermission.class))
            {
                targetContainer = shared;
            }
            else if (project != null && project.hasPermission(schema.getUser(), UpdatePermission.class))
            {
                targetContainer = project;
            }
            else
            {
                targetContainer = schema.getContainer();
            }
            for (InstrumentNickname instrumentNickname : result)
            {
                instrumentNickname.setContainer(targetContainer);
            }
        }

        return result;
    }

    private void addNameMatch(Map<NicknameKey, InstrumentNickname> result, List<InstrumentNickname> matches, Container container)
    {
        for (InstrumentNickname match : matches)
        {
            if (match.getContainer().equals(container))
            {
                NicknameKey key = new NicknameKey(match.getSerialNumber(), match.getModel());
                result.putIfAbsent(key, match);
            }
        }
    }

    /**
     * Delete just the targetedms run and its child tables
     * Pulled out into separate method so could be called by itself from data handlers
     * @param runIds targetedms.run.id values
     */
    public static void deleteRuns(List<Long> runIds, Container c, User user, boolean containerDeletion)
    {
        List<Long> cantDelete = new ArrayList<>();
        List<TargetedMSRun> runsToDelete = new ArrayList<>();
        for (long runId: runIds)
        {
            TargetedMSRun run = getRun(runId);
            if (run == null || run.isDeleted())
            {
                continue;
            }
            if (!run.getContainer().equals(c) && !run.getContainer().hasPermission(user, DeletePermission.class))
            {
               cantDelete.add(runId);
            }
            runsToDelete.add(run);
        }

        if (!cantDelete.isEmpty())
        {
            throw new UnauthorizedException("User does not have permissions to delete run " + (cantDelete.size() > 1 ? "Ids" : "Id")
                    + " " + StringUtils.join(cantDelete, ',')
                    + ". " + (cantDelete.size() > 1 ? "They are" : "It is") + " not in container " + c.getName());
        }

        Set<Container> containers = new HashSet<>();

        for (TargetedMSRun run : runsToDelete)
        {
            // Don't bother migrating the representative state if the whole container is getting deleted
            if (!containerDeletion)
            {
                // Revert the representative state if any of the runs are representative at the protein or peptide level.
                if (run.isRepresentative())
                {
                    PipeRoot root = PipelineService.get().getPipelineRootSetting(run.getContainer());
                    if (null != root)
                    {
                        LocalDirectory localDirectory = LocalDirectory.create(root);
                        try
                        {
                            RepresentativeStateManager.setRepresentativeState(user, run.getContainer(), localDirectory, run, RunRepresentativeDataState.NotRepresentative);
                        }
                        finally
                        {
                            localDirectory.cleanUpLocalDirectory();
                        }
                    }
                    else
                    {
                        throw new RuntimeException("Pipeline root not found.");
                    }
                }
            }

            containers.add(run.getContainer());
        }

        // We may have deleted the last set of data for a given metric
        containers.forEach(c2 -> TargetedMSManager.get().clearQCMetricCache(c2, true));

        // Mark all the runs for deletion
        SQLFragment markDeleted = new SQLFragment("UPDATE " + getTableInfoRuns() + " SET ExperimentRunLSID = NULL, DataId = NULL, SkydDataId = NULL, Deleted=?, Modified=? ", Boolean.TRUE, new Date());
        SimpleFilter where = new SimpleFilter();
        where.addInClause(FieldKey.fromParts("Id"), runIds);
        markDeleted.append(where.getSQLFragment(getSqlDialect()));
        new SqlExecutor(getSchema()).execute(markDeleted);

        try
        {   //deleting audit log data for these runs.
            SkylineAuditLogManager auditMgr = new SkylineAuditLogManager(c, null);
            for (Long runId : runIds)
                auditMgr.deleteDocumentVersionLog(runId);
        }
        catch (AuditLogException e)
        {
            throw new RuntimeException("Error while deleting document's audit log", e);
        }


        // and then delete them
        purgeDeletedRuns();
    }

    public static TargetedMSRun getRunForPrecursor(long precursorId)
    {
        String sql = "SELECT run.* FROM "+
                     getTableInfoRuns()+" AS run, "+
                     getTableInfoPeptideGroup()+" AS pg, "+
                     getTableInfoGeneralMolecule()+" AS gm, "+
                     getTableInfoGeneralPrecursor()+" AS gp "+
                     "WHERE run.Id=pg.RunId "+
                     "AND pg.Id=gm.PeptideGroupId "+
                     "AND gm.Id=gp.GeneralMoleculeId "+
                     "AND gp.Id=?";
        SQLFragment sf = new SQLFragment(sql);
        sf.add(precursorId);

        TargetedMSRun run = new SqlSelector(getSchema(), sf).getObject(TargetedMSRun.class);
        if(run == null)
        {
            throw new NotFoundException("No run found for precursor: "+precursorId);
        }
        return run;
    }

    @NotNull
    public static TargetedMSRun getRunForGeneralMolecule(long id)
    {
        String sql = "SELECT run.* FROM "+
                     getTableInfoRuns()+" AS run, "+
                     getTableInfoPeptideGroup()+" AS pg, "+
                     getTableInfoGeneralMolecule()+" AS gm "+
                     "WHERE run.Id=pg.RunId "+
                     "AND pg.Id=gm.PeptideGroupId "+
                     "AND gm.Id=?";
        SQLFragment sf = new SQLFragment(sql);
        sf.add(id);

        TargetedMSRun run = new SqlSelector(getSchema(), sf).getObject(TargetedMSRun.class);
        if(run == null)
        {
            throw new NotFoundException("No run found for general molecule: " + id);
        }
        return run;
    }

    public static Set<String> getDistinctPeptides(Container c)
    {
        SQLFragment sqlFragment = new SQLFragment("SELECT DISTINCT(p.Sequence) FROM ");
        sqlFragment.append(TargetedMSManager.getTableInfoPeptide(), "p").append(" INNER JOIN ");
        sqlFragment.append(TargetedMSManager.getTableInfoGeneralMolecule(), "gm").append(" ON p.Id = gm.Id INNER JOIN ");
        sqlFragment.append(TargetedMSManager.getTableInfoPeptideGroup(), "pg").append(" ON gm.PeptideGroupId = pg.Id INNER JOIN ");
        sqlFragment.append(TargetedMSManager.getTableInfoRuns(), "r").append(" ON r.Id = pg.RunId AND r.Container = ?");
        sqlFragment.add(c);

        return new TreeSet<>(new SqlSelector(getSchema(), sqlFragment).getCollection(String.class));
    }

    public static Set<String> getDistinctMolecules(Container c)
    {
        SQLFragment sqlFragment = new SQLFragment("SELECT DISTINCT(m.IonFormula) FROM ");
        sqlFragment.append(TargetedMSManager.getTableInfoMolecule(), "m").append(" INNER JOIN ");
        sqlFragment.append(TargetedMSManager.getTableInfoGeneralMolecule(), "gm").append(" ON m.Id = gm.Id INNER JOIN ");
        sqlFragment.append(TargetedMSManager.getTableInfoPeptideGroup(), "pg").append(" ON gm.PeptideGroupId = pg.Id INNER JOIN ");
        sqlFragment.append(TargetedMSManager.getTableInfoRuns(), "r").append(" ON r.Id = pg.RunId AND r.Container = ? AND m.IonFormula IS NOT NULL");
        sqlFragment.add(c);

        return new TreeSet<>(new SqlSelector(getSchema(), sqlFragment).getCollection(String.class));
    }

    @Nullable
    public static Integer getPeptideGroupPeptideCount(@Nullable TargetedMSRun run, long peptideGroupId)
    {
        if (run != null && peptideGroupId > 0)
        {
            SQLFragment sql = new SQLFragment("SELECT COUNT(p.id) FROM ").append(TargetedMSManager.getTableInfoPeptide(), "p")
                    .append(" INNER JOIN ")
                    .append(TargetedMSManager.getTableInfoGeneralMolecule(), "gm").append(" ON p.Id = gm.Id ")
                    .append(" INNER JOIN ")
                    .append(TargetedMSManager.getTableInfoPeptideGroup(), "pg").append(" ON gm.PeptideGroupId = pg.Id ")
                    .append(" AND pg.RunId = ? AND pg.Id = ?");
            sql.add(run.getId());
            sql.add(peptideGroupId);
            return new SqlSelector(TargetedMSSchema.getSchema(), sql).getObject(Integer.class);
        }
        return null;
    }

    @Nullable
    public static Integer getPeptideGroupMoleculeCount(@Nullable TargetedMSRun run, long peptideGroupId)
    {
        if (run != null && peptideGroupId > 0)
        {
            SQLFragment sql = new SQLFragment("SELECT COUNT(m.id) FROM ").append(TargetedMSManager.getTableInfoMolecule(), "m")
                    .append(" INNER JOIN ")
                    .append(TargetedMSManager.getTableInfoGeneralMolecule(), "gm").append(" ON m.Id = gm.Id ")
                    .append(" INNER JOIN ")
                    .append(TargetedMSManager.getTableInfoPeptideGroup(), "pg").append(" ON gm.PeptideGroupId = pg.Id ")
                    .append(" AND pg.RunId = ? AND pg.Id = ?");
            sql.add(run.getId());
            sql.add(peptideGroupId);
            return new SqlSelector(TargetedMSSchema.getSchema(), sql).getObject(Integer.class);
        }
        return null;
    }

    private static SQLFragment getDependentSampleFileReplicateDeleteSql(TableInfo fromTable, String replicateId, Container container)
    {
        return new SQLFragment()
                .DELETE_FROM().append(fromTable)
                .WHERE().appendIdentifier(replicateId).IN().append(getEmptyReplicateIdsSql(container, "Id"));
    }

    private static void deletePredictorsForUnusedReplicates(Container container)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(getTableInfoPredictor())
                .WHERE().unsafeAppend("Id").IN().append(getEmptyReplicateIdsSql(container, "CePredictorId"))
                .OR().unsafeAppend("Id").IN().append(getEmptyReplicateIdsSql(container, "DpPredictorId")));
    }

    private static SQLFragment getEmptyReplicateIdsSql(Container container, String selectColumn)
    {
        // Get all the replicates in this container which no longer have any sample files. 
        SQLFragment sql = new SQLFragment("( SELECT rep.").append(selectColumn).append(" FROM targetedms.replicate rep ");
        sql.append(" LEFT OUTER JOIN targetedms.samplefile sf ON rep.Id = sf.ReplicateId ");
        sql.append(" INNER JOIN targetedms.runs r on rep.runId = r.Id ");
        sql.append(" WHERE r.container = ").appendValue(container);
        sql.append(" AND sf.ReplicateId IS NULL )"); // No sample files for this replicate
        return sql;
    }

    private static boolean fileIsReferenced(@NotNull URI uri)
    {
        SQLFragment sql = new SQLFragment("SELECT sf.Id FROM ");
        sql.append(getTableInfoReplicate(), "rep");
        sql.append(", ");
        sql.append(getTableInfoSampleFile(), "sf");
        sql.append(", ");
        sql.append(getTableInfoRuns(), "r");
        sql.append(", ");
        sql.append(ExperimentService.get().getTinfoData(), "d");
        sql.append( " WHERE rep.Id = sf.ReplicateId AND rep.RunId = r.Id AND d.RowId = r.DataId AND d.DataFileUrl = ?");
        sql.add(FileUtil.uriToString(uri));

        return new SqlSelector(getSchema(), sql).exists();
    }

    @NotNull
    private static List<String> deleteFileWithLogging(@NotNull Path file, @NotNull List<String> logs)
    {
        String logMsg = "Deleting " + file;
        logs.add(logMsg);
        _log.info(logMsg);

        boolean success;
        try
        {
            success = Files.deleteIfExists(file);
        }
        catch (IOException e)
        {
            success = false;
        }

        if (!success)
        {
            logMsg = "Unable to delete " + file;
            logs.add(logMsg);
            _log.warn(logMsg);
        }

        return logs;
    }

    public static List<GuideSet> getGuideSets(Container c, User u)
    {
        TargetedMSSchema schema = new TargetedMSSchema(u, c);
        TableInfo table = schema.getTableOrThrow("GuideSetForOutliers", null);
        return new TableSelector(table, null, new Sort("TrainingStart")).getArrayList(GuideSet.class);
    }

    private static void deleteRunForFile(URI uri, Container c, User u)
    {
        // Fix issue 33828 by handing legacy URI; TODO: possibly refactor with FileQueryUpdateService.getQueryFilter; also, should we filter by container?
        TableInfo expDataTable = ExperimentService.get().getTinfoData();
        String dataFileUrl = FileUtil.uriToString(uri).replaceFirst("^file:/+", "/");
        SimpleFilter filter = new SimpleFilter(new SimpleFilter.OrClause(
                new CompareType.EqualsCompareClause(FieldKey.fromParts("DataFileUrl"), CompareType.EQUAL, dataFileUrl),
                new CompareType.EqualsCompareClause(FieldKey.fromParts("DataFileUrl"), CompareType.EQUAL, "file:" + dataFileUrl),
                new CompareType.EqualsCompareClause(FieldKey.fromParts("DataFileUrl"), CompareType.EQUAL, "file://" + dataFileUrl)
        ));
        filter.addCondition(FieldKey.fromParts("RunId"), null, CompareType.NONBLANK);

        Set<Integer> runIds = new HashSet<>();
        for (Map<String, Object> map : new TableSelector(expDataTable, Collections.singleton("RunId"), filter, null).getMapCollection())
            runIds.add((Integer) map.get("runId"));

        ExperimentService expService = ExperimentService.get();
        for (Integer runId : runIds)
            expService.deleteExperimentRunsByRowIds(c, u, runId);
    }

    @NotNull
    public static List<String> purgeUnreferencedFiles(@NotNull Set<URI> fileURIs, Container c, User u)
    {
        List<String> logMsgs = new ArrayList<>();
        String logMsg;

        for (URI uri : fileURIs)
        {
            if (!fileIsReferenced(uri))
            {
                try
                {
                    deleteRunForFile(uri, c, u);

                    // Remove .sky.zip from file name to get directory name
                    Path file = FileUtil.getPath(c, uri);
                    String dirName = FilenameUtils.removeExtension(FilenameUtils.removeExtension(FileUtil.getFileName(file)));

                    Path dir = file.getParent().resolve(dirName);
                    Path viewFile = file.getParent().resolve(dirName + ".sky.view");
                    Path skydFile = file.getParent().resolve(dirName + ".skyd");

                    logMsg = "All the related sampleFiles for " + file + " have been updated with newer data.";
                    logMsgs.add(logMsg);
                    _log.info(logMsg);

                    logMsgs = deleteFileWithLogging(file, logMsgs);

                    if (Files.exists(viewFile))
                        logMsgs = deleteFileWithLogging(viewFile, logMsgs);

                    if (Files.exists(skydFile))
                        logMsgs = deleteFileWithLogging(skydFile, logMsgs);

                    if (Files.isDirectory(dir))
                    {
                        logMsg = "Deleting directory " + dir;
                        logMsgs.add(logMsg);
                        _log.info(logMsg);
                        FileUtil.deleteDir(dir);
                    }
                }
                catch (IOException e)
                {
                    logMsg = "Unable to delete unzipped directory from file "; // + file;        TODO
                    _log.warn(logMsg);
                    logMsgs.add(logMsg);
                }
            }
        }
        return logMsgs;
    }

    public static void purgeUnreferencedReplicates(Container container)
    {
        execute(getDependentSampleFileReplicateDeleteSql(getTableInfoReplicateAnnotation(), "ReplicateId", container));
        execute(getDependentSampleFileReplicateDeleteSql(getTableInfoQCMetricExclusion(), "ReplicateId", container));
        execute(getDependentSampleFileReplicateDeleteSql(getTableInfoReplicate(), "Id", container));

        deletePredictorsForUnusedReplicates(container);
    }

    /**
     * @return the source file path for a sampleFile
     */
    @Nullable
    public static String getSampleFileUploadFile(long sampleFileId)
    {
        SQLFragment sql = new SQLFragment("SELECT d.DataFileUrl FROM ");
        sql.append(getTableInfoReplicate(), "rep");
        sql.append(", ");
        sql.append(getTableInfoSampleFile(), "sf");
        sql.append(", ");
        sql.append(getTableInfoRuns(), "r");
        sql.append(", ");
        sql.append(ExperimentService.get().getTinfoData(), "d");
        sql.append(" WHERE rep.Id = sf.ReplicateId AND rep.RunId = r.Id AND d.RowId = r.DataId AND sf.Id = ? ");
        sql.add(sampleFileId);

        var map = new SqlSelector(getSchema(), sql).getMap();
        String filePath = null;
        if(map != null)
        {
            filePath = (String) map.get("dataFileUrl");
        }
        return filePath != null && !filePath.isEmpty() ? filePath : null;
    }

    /**
     * @return the file paths of the Skyline documents containing the given sample files
     */
    @NotNull
    public static List<String> deleteSampleFilesAndDependencies(List<Long> sampleFileIds)
    {
        purgeDeletedSampleFiles(sampleFileIds);

        List<String> files = sampleFileIds.stream().map(TargetedMSManager::getSampleFileUploadFile).collect(Collectors.toList());

        execute(getSqlDialect().appendInClauseSql(new SQLFragment("DELETE FROM " + getTableInfoSampleFile() + " WHERE Id "), sampleFileIds));

        return files;
    }

    public static void purgeDeletedSampleFiles(List<Long> sampleFileIds)
    {
        if (sampleFileIds == null || sampleFileIds.isEmpty())
            return;

        SQLFragment whereClause = getSqlDialect().appendInClauseSql(new SQLFragment(" WHERE SampleFileId "), sampleFileIds);

        // --- Delete from TransitionChromInfo and dependent tables ---
        // Create a temporary table that will contain the TransitionChromInfo Ids to be deleted.
        String transitionChromInfoIdsTempTableName = createTempChromInfoIdsTable(getTableInfoTransitionChromInfo(), "TransitionChromInfoIds", whereClause);

        // Delete from TransitionChromInfoAnnotation (dependent of TransitionChromInfo)
        execute(getTempChromInfoIdsDependentDeleteSql(getTableInfoTransitionChromInfoAnnotation(), "TransitionChromInfoId", transitionChromInfoIdsTempTableName));

        // Delete from TransitionAreaRatio (dependent of TransitionChromInfo)
        execute(getTempChromInfoIdsDependentDeleteSql(getTableInfoTransitionAreaRatio(), "TransitionChromInfoId", transitionChromInfoIdsTempTableName));

        // Delete from TransitionChromInfo
        execute(getTempChromInfoIdsDependentDeleteSql(getTableInfoTransitionChromInfo(), "Id", transitionChromInfoIdsTempTableName));

        // Delete the temporary table
        new SqlExecutor(TargetedMSSchema.getSchema()).execute(SQLFragment.unsafe("DROP TABLE ").appendIdentifier(transitionChromInfoIdsTempTableName));
        _log.debug("Deleted old data from TransitionChromInfo and dependent tables.");


        // --- Delete from PrecursorChromInfo and dependent tables ---
        // Create a temporary table that will contain the PrecursorChromInfo Ids to be deleted.
        String precursorChromInfoIdsTempTableName = createTempChromInfoIdsTable(getTableInfoPrecursorChromInfo(), "PrecursorChromInfoIds", whereClause);

        // Delete from PrecursorChromInfoAnnotation (dependent of PrecursorChromInfo)
        execute(getTempChromInfoIdsDependentDeleteSql(getTableInfoPrecursorChromInfoAnnotation(), "PrecursorChromInfoId", precursorChromInfoIdsTempTableName));

        // Delete from PrecursorAreaRatio (dependent of PrecursorChromInfo)
        execute(getTempChromInfoIdsDependentDeleteSql(getTableInfoPrecursorAreaRatio(), "PrecursorChromInfoId", precursorChromInfoIdsTempTableName));

        // Delete from QCMetricCache (dependent of PrecursorChromInfo and SampleFile)
        execute(getTempChromInfoIdsDependentDeleteSql(getTableInfoQCMetricCache(), "PrecursorChromInfoId", precursorChromInfoIdsTempTableName));
        execute(new SQLFragment("DELETE FROM ").append(getTableInfoQCMetricCache()).append(whereClause));

        // Delete from PrecursorChromInfo
        execute(getTempChromInfoIdsDependentDeleteSql(getTableInfoPrecursorChromInfo(), "Id", precursorChromInfoIdsTempTableName));

        // Delete the temporary table
        new SqlExecutor(TargetedMSSchema.getSchema()).execute(SQLFragment.unsafe("DROP TABLE ").appendIdentifier(precursorChromInfoIdsTempTableName));
        _log.debug("Deleted old data from PrecursorChromInfo and dependent tables.");


        // Delete from PeptideAreaRatio (dependent of GeneralMoleculeChromInfo)
        execute(getDependentSampleFileDeleteSql(getTableInfoPeptideAreaRatio(), "PeptideChromInfoId", getTableInfoGeneralMoleculeChromInfo(), whereClause));

        // Delete from GeneralMoleculeChromInfo
        execute(new SQLFragment("DELETE FROM ").append(getTableInfoGeneralMoleculeChromInfo()).append(whereClause));
        _log.debug("Deleted old data from GeneralMoleculeChromInfo and dependent tables.");


        // Delete from QCTraceMetricValues
        execute(new SQLFragment("DELETE FROM ").append(getTableQCTraceMetricValues()).append(whereClause));

        // Delete from SampleFileChromInfo
        execute(new SQLFragment("DELETE FROM ").append(getTableInfoSampleFileChromInfo()).append(whereClause));
    }

    private static String createTempChromInfoIdsTable(TableInfo tableInfo, String tempTableNamePrefix, SQLFragment whereClause)
    {
        final String suffix = StringUtilsLabKey.getPaddedUniquifier(9);
        final String tempTableName = TargetedMSManager.getSqlDialect().getTempTablePrefix() +  tempTableNamePrefix + suffix;
        new SqlExecutor(TargetedMSSchema.getSchema()).execute(SQLFragment.unsafe("CREATE ")
                .append(TargetedMSManager.getSqlDialect().getTempTableKeywordAsSql())
                .unsafeAppend(" TABLE ").appendIdentifier(tempTableName)
                .unsafeAppend(" ( Id BIGINT NOT NULL PRIMARY KEY )"));

        SQLFragment insertSql = new SQLFragment("INSERT INTO ").append(tempTableName)
                .append(" (Id) ")
                .append(" (SELECT Id FROM ").append(tableInfo)
                .append(whereClause)
                .append(") ");
        new SqlExecutor(getSchema()).execute(insertSql);
        return tempTableName;
    }

    private static SQLFragment getDependentSampleFileDeleteSql(TableInfo fromTable, String fromFk, TableInfo dependentTable, SQLFragment whereClause)
    {
        return new SQLFragment("DELETE FROM " + fromTable + " WHERE " + fromFk + " IN (SELECT Id FROM " + dependentTable).append(whereClause).append(")");
    }

    private static SQLFragment getTempChromInfoIdsDependentDeleteSql(TableInfo fromTable, String fromFk, String tempIdsTable)
    {
        return new SQLFragment("DELETE FROM " + fromTable + " WHERE " + fromFk + " IN (SELECT Id FROM " + tempIdsTable).append(")");
    }

    /** Actually delete runs that have been marked as deleted from the database */
    private static void purgeDeletedRuns()
    {
        deleteRunDependent(getTableInfoPTMPercentsGroupedPrepivotCache());
        // Delete from FoldChange
        deleteRunDependent(getTableInfoFoldChange());
        // Delete from CalibrationCurve
        deleteRunDependent(getTableInfoCalibrationCurve());

        SQLFragment whereClause = new SQLFragment("WHERE r.Deleted = ?", true);

        // Delete from TransitionChromInfoAnnotation
        deleteTransitionChromInfoDependent(getTableInfoTransitionChromInfoAnnotation(), whereClause);
        // Delete from TransitionAreaRatio
        deleteTransitionChromInfoDependent(getTableInfoTransitionAreaRatio(), whereClause);

        // Delete from PrecursorChromInfoAnnotation
        deletePrecursorChromInfoDependent(getTableInfoPrecursorChromInfoAnnotation());
        // Delete from PrecursorAreaRatio
        deletePrecursorChromInfoDependent(getTableInfoPrecursorAreaRatio());

        // Delete from PeptideAreaRatio
        deleteGeneralMoleculeChromInfoDependent(getTableInfoPeptideAreaRatio());

        // Delete from TransitionChromInfo
        deleteSampleFileDependent(getTableInfoTransitionChromInfo());
        // Delete from TransitionAnnotation
        deleteGeneralTransitionDependent(getTableInfoTransitionAnnotation(), "TransitionId", whereClause);
        // Delete from TransitionLoss
        deleteGeneralTransitionDependent(getTableInfoTransitionLoss(), "TransitionId", whereClause);
        // Delete from TransitionOptimization
        deleteGeneralTransitionDependent(getTableInfoTransitionOptimization(), "TransitionId", whereClause);
        // Delete from MoleculeTransition
        deleteGeneralTransitionDependent(getTableInfoMoleculeTransition(), "TransitionId", whereClause);
        // Delete from Transition
        deleteGeneralTransitionDependent(getTableInfoTransition(), "Id", whereClause);

        //Delete GeneralTransition
        deleteGeneralPrecursorDependent(getTableInfoGeneralTransition(), "GeneralPrecursorId");
        // Delete from PrecursorChromInfo
        deleteSampleFileDependent(getTableInfoPrecursorChromInfo());
        // Delete from PrecursorAnnotation
        deleteGeneralPrecursorDependent(getTableInfoPrecursorAnnotation(), "PrecursorId");
        // Delete from BiblioSpecLibInfo
        deleteGeneralPrecursorDependent(getTableInfoBibliospec(), "PrecursorId");
        // Delete from HunterLibInfo
        deleteGeneralPrecursorDependent(getTableInfoHunterLib(), "PrecursorId");
        // Delete from NistLibInfo
        deleteGeneralPrecursorDependent(getTableInfoNistLib(), "PrecursorId");
        // Delete from SpectrastLibInfo
        deleteGeneralPrecursorDependent(getTableInfoSpectrastLib(), "PrecursorId");
        // Delete from ChromatogramLibInfo
        deleteGeneralPrecursorDependent(getTableInfoChromatogramLib(), "PrecursorId");
        // Delete from Precursor
        deleteGeneralPrecursorDependent(getTableInfoPrecursor(), "Id");
        //Delete from MoleculePrecursor
        deleteGeneralPrecursorDependent(getTableInfoMoleculePrecursor(), "Id");

        //Delete GeneralPrecursor
        deleteGeneralMoleculeDependent(getTableInfoGeneralPrecursor(), "GeneralMoleculeId");
        // Delete from GeneralMoleculeAnnotation
        deleteGeneralMoleculeDependent(getTableInfoGeneralMoleculeAnnotation(), "GeneralMoleculeId");
        // Delete from GeneralMoleculeChromInfo
        deleteGeneralMoleculeDependent(getTableInfoGeneralMoleculeChromInfo(), "GeneralMoleculeId");

        // Delete from PeptideStructuralModification
        deleteGeneralMoleculeDependent(getTableInfoPeptideStructuralModification(), "PeptideId");
        // Delete from PeptideIsotopeModification
        deleteGeneralMoleculeDependent(getTableInfoPeptideIsotopeModification(), "PeptideId");
        // Delete from Molecule
        deleteGeneralMoleculeDependent(getTableInfoMolecule(), "Id");
        // Delete from Peptide
        deleteGeneralMoleculeDependent(getTableInfoPeptide(), "Id");

        //Delete from GeneralMolecule
        deletePeptideGroupDependent(getTableInfoGeneralMolecule());
        // Delete from Protein
        deletePeptideGroupDependent(getTableInfoProtein());
        // Delete from PeptideGroupAnnotation
        deletePeptideGroupDependent(getTableInfoPeptideGroupAnnotation());

        // Delete from QCTraceMetricValues
        deleteSampleFileDependent(getTableQCTraceMetricValues());

        // Delete from SampleFileChromInfo
        deleteSampleFileDependent(getTableInfoSampleFileChromInfo());

        // Delete from sampleFile
        deleteReplicateDependent(getTableInfoSampleFile());
        // Delete from ReplicateAnnotation
        deleteReplicateDependent(getTableInfoReplicateAnnotation());
        // Delete from QCMetricExclusion
        deleteReplicateDependent(getTableInfoQCMetricExclusion());

        // Delete from IsolationWindow
        deleteIsolationSchemeDependent(getTableInfoIsolationWindow());

        // Delete from MeasuredDriftTime
        deleteDriftTimePredictionSettingsDependent(getTableInfoMeasuredDriftTime());

        // Delete from PeptideGroup
        deleteRunDependent(getTableInfoPeptideGroup());
        // Delete from Replicate
        deleteRunDependent(getTableInfoReplicate());
        // Delete from TransitionInstrumentSettings
        deleteRunDependent(getTableInfoTransInstrumentSettings());
        // Delete from Instrument
        deleteRunDependent(getTableInfoInstrument());
        // Delete from RetentionTimePredictionSettings
        deleteRunDependent(getTableInfoRetentionTimePredictionSettings());
        // Delete from DriftTimePredictionSettings
        deleteRunDependent(getTableInfoDriftTimePredictionSettings());

        // Delete from PredictorSettings and Predictor
        // This has to be done BEFORE deleting from TransitionPredictionSettings and
        // AFTER deleting from Replicate (
        deleteTransitionPredictionSettingsDependent();

        // Delete from TransitionFullScanSettings
        deleteRunDependent(getTableInfoTransitionFullScanSettings());
        // Delete from IsotopeEnrichment (part of Full Scan settings)
        deleteRunDependent(getTableInfoIsotopeEnrichment());
        // Delete from ModificationSettings
        deleteRunDependent(getTableInfoModificationSettings());
        // Delete from RunStructuralModification
        deleteRunDependent(getTableInfoRunStructuralModification());
        // Delete from RunIsotopeModification
        deleteRunDependent(getTableInfoRunIsotopeModification());
        // Delete from IsotopeLabel
        deleteRunDependent(getTableInfoIsotopeLabel());
        // Delete from LibrarySettings
        deleteRunDependent(getTableInfoLibrarySettings());
        // Delete from SpectrumLibrary
        deleteRunDependent(getTableInfoSpectrumLibrary());
        // Delete from RunEnzyme
        deleteRunDependent(getTableInfoRunEnzyme());
        // Delete from AnnotationSettings
        deleteRunDependent(getTableInfoAnnotationSettings());
        // Delete from GroupComparisons
        deleteRunDependent(getTableInfoGroupComparisonSettings());
        // Delete from CalibrationCurve
        deleteRunDependent(getTableInfoQuantificationSettings());
        // Delete from IsolationScheme
        deleteRunDependent(getTableInfoIsolationScheme());

        // Delete from all list-related tables
        deleteListDependent();

        // Get a list of runs to be deleted so that we can flush them from the cache
        SQLFragment sql = new SQLFragment("SELECT Id FROM " + getTableInfoRuns() + " WHERE Deleted =  ?", true);
        List<Long> deletedRunIds = new SqlSelector(getSchema(), sql).getArrayList(Long.class);

        // Delete from runs
        execute(new SQLFragment().DELETE_FROM().append(getTableInfoRuns()).WHERE().unsafeAppend("Deleted = ?", true));

        // Remove any cached results for the deleted runs
        if (!deletedRunIds.isEmpty())
        {
            ModificationManager.removeRunCachedResults(deletedRunIds);
            PeptideManager.removeRunCachedResults(deletedRunIds);
            PrecursorManager.removeRunCachedResults(deletedRunIds);
        }
    }

    public static void deleteTransitionChromInfoDependent(TableInfo tableInfo, SQLFragment whereClause)
    {
        execute(new SQLFragment(" DELETE FROM " + tableInfo +
                " WHERE TransitionChromInfoId IN (SELECT tci.Id FROM " + getTableInfoTransitionChromInfo() + " tci " +
                " INNER JOIN " + getTableInfoSampleFile() + " s ON tci.SampleFileId = s.Id " +
                " INNER JOIN " + getTableInfoReplicate() + " rep ON s.ReplicateId = rep.Id " +
                " INNER JOIN " + getTableInfoRuns() + " r ON rep.RunId = r.Id ").
                append(whereClause).
                append(")"));
    }

    public static void deletePrecursorChromInfoDependent(TableInfo tableInfo)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().unsafeAppend("PrecursorChromInfoId").IN().LP()
                .SELECT().unsafeAppend("pci.Id")
                .FROM().append(getTableInfoPrecursorChromInfo(), "pci")
                .INNER_JOIN().append(getTableInfoSampleFile(), "s").ON().unsafeAppend("pci.SampleFileId = s.Id")
                .INNER_JOIN().append(getTableInfoReplicate(), "rep").ON().unsafeAppend("s.ReplicateId = rep.Id")
                .INNER_JOIN().append(getTableInfoRuns(), "r").ON().unsafeAppend("rep.RunId = r.Id")
                .WHERE().unsafeAppend("r.Deleted = ?", true).RP());
    }

    public static void deleteGeneralMoleculeChromInfoDependent(TableInfo tableInfo)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().unsafeAppend("PeptideChromInfoId").IN().LP()
                .SELECT().unsafeAppend("mci.Id")
                .FROM().append(getTableInfoGeneralMoleculeChromInfo(), "mci")
                .INNER_JOIN().append(getTableInfoSampleFile(), "s").ON().unsafeAppend("mci.SampleFileId = s.Id")
                .INNER_JOIN().append(getTableInfoReplicate(), "rep").ON().unsafeAppend("s.ReplicateId = rep.Id")
                .INNER_JOIN().append(getTableInfoRuns(), "r").ON().unsafeAppend("rep.RunId = r.Id")
                .WHERE().unsafeAppend("r.Deleted = ?", true).RP());
    }

    public static void deleteGeneralTransitionDependent(TableInfo tableInfo, String colName, SQLFragment whereClause)
    {
        execute(new SQLFragment(" DELETE FROM " + tableInfo +
                " WHERE " + colName + " IN (SELECT gt.Id FROM " + getTableInfoGeneralTransition() + " gt "+
                " INNER JOIN " + getTableInfoGeneralPrecursor() + " gp ON gt.GeneralPrecursorId = gp.Id "+
                " INNER JOIN " + getTableInfoGeneralMolecule() + " gm ON gp.GeneralMoleculeId = gm.Id " +
                " INNER JOIN " + getTableInfoPeptideGroup() + " pg ON gm.PeptideGroupId = pg.Id " +
                " INNER JOIN " + getTableInfoRuns() + " r ON pg.RunId = r.Id ").append(whereClause).append(")"));
    }

    public static void deleteSampleFileDependent(TableInfo tableInfo, SQLFragment whereClause)
    {
        execute(new SQLFragment(" DELETE FROM ").append(tableInfo).append(" WHERE SampleFileId IN ")
                .append(" (SELECT sf.Id FROM ").append(getTableInfoSampleFile(), "sf")
                .append(" INNER JOIN ").append(getTableInfoReplicate(), "rep").append(" ON rep.Id = sf.ReplicateId ")
                .append(" INNER JOIN ").append(getTableInfoRuns(), "r").append(" ON rep.RunId = r.Id ")
                .append(whereClause).append(")"));
    }

    private static void deleteGeneralPrecursorDependent(TableInfo tableInfo, String colName)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().appendIdentifier(colName).IN().LP()
                .SELECT().unsafeAppend("gp.Id")
                .FROM().append(getTableInfoGeneralPrecursor(), "gp")
                .INNER_JOIN().append(getTableInfoGeneralMolecule(), "gm").ON().unsafeAppend("gp.GeneralMoleculeId = gm.Id")
                .INNER_JOIN().append(getTableInfoPeptideGroup(), "pg").ON().unsafeAppend("gm.PeptideGroupId = pg.Id")
                .INNER_JOIN().append(getTableInfoRuns(), "r").ON().unsafeAppend("pg.RunId = r.Id")
                .WHERE().unsafeAppend("r.Deleted = ?", true).RP());
    }

    private static void deleteGeneralMoleculeDependent(TableInfo tableInfo, String colName)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().appendIdentifier(colName).IN().LP()
                .SELECT().unsafeAppend("gm.Id")
                .FROM().append(getTableInfoGeneralMolecule(), "gm")
                .INNER_JOIN().append(getTableInfoPeptideGroup(), "pg").ON().unsafeAppend("gm.PeptideGroupId = pg.Id")
                .INNER_JOIN().append(getTableInfoRuns(), "r").ON().unsafeAppend("pg.RunId = r.Id")
                .WHERE().unsafeAppend("r.Deleted = ?", true).RP());
    }

    private static void deletePeptideGroupDependent(TableInfo tableInfo)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().unsafeAppend("PeptideGroupId").IN().LP()
                .SELECT().unsafeAppend("pg.Id")
                .FROM().append(getTableInfoPeptideGroup(), "pg")
                .INNER_JOIN().append(getTableInfoRuns(), "r").ON().unsafeAppend("pg.RunId = r.Id")
                .WHERE().unsafeAppend("r.Deleted = ?", true).RP());
    }

    private static void deleteRunDependent(TableInfo tableInfo)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().unsafeAppend("RunId").IN().LP()
                .SELECT().unsafeAppend("Id")
                .FROM().append(getTableInfoRuns())
                .WHERE().unsafeAppend("Deleted = ?", true).RP());
    }

    private static void deleteReplicateDependent(TableInfo tableInfo)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().unsafeAppend("ReplicateId").IN().LP()
                .SELECT().unsafeAppend("rep.Id")
                .FROM().append(getTableInfoReplicate(), "rep")
                .INNER_JOIN().append(getTableInfoRuns(), "r").ON().unsafeAppend("rep.RunId = r.Id")
                .WHERE().unsafeAppend("r.Deleted = ?", true).RP());
    }

    private static void deleteSampleFileDependent(TableInfo tableInfo)
    {
        deleteSampleFileDependent(tableInfo, new SQLFragment(" WHERE r.Deleted = ?", true));
    }

    private static void deleteTransitionPredictionSettingsDependent()
    {
        SQLFragment cePredictorIds = new SQLFragment()
                .SELECT().unsafeAppend("CePredictorId")
                .FROM().append(getTableInfoTransitionPredictionSettings(), "tps").COMMA().append(getTableInfoRuns(), "r")
                .WHERE().unsafeAppend("r.Id = tps.RunId AND r.Deleted = ?", true);
        SQLFragment dpPredictorIds = new SQLFragment()
                .SELECT().unsafeAppend("DpPredictorId")
                .FROM().append(getTableInfoTransitionPredictionSettings(), "tps").COMMA().append(getTableInfoRuns(), "r")
                .WHERE().unsafeAppend("r.Id = tps.RunId AND r.Deleted = ?", true);
        execute(new SQLFragment()
                .DELETE_FROM().append(getTableInfoPredictorSettings())
                .WHERE().unsafeAppend("PredictorId").IN().LP()
                .SELECT().unsafeAppend("Id")
                .FROM().append(getTableInfoPredictor())
                .WHERE().unsafeAppend("Id").IN().LP().append(cePredictorIds).RP()
                .OR().unsafeAppend("Id").IN().LP().append(dpPredictorIds).RP()
                .RP());

        List<Long> predictorsToDelete = getPredictorsToDelete();

        // Delete from TransitionPredictionSettings
        deleteRunDependent(getTableInfoTransitionPredictionSettings());

        if (!predictorsToDelete.isEmpty())
        {
            // Delete predictors
            execute(new SQLFragment("DELETE FROM ").append(getTableInfoPredictor()).append(" WHERE Id")
                    .appendInClause(predictorsToDelete, getSqlDialect()));
        }
    }

    private static void deleteIsolationSchemeDependent(TableInfo tableInfo)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().unsafeAppend("IsolationSchemeId").IN().LP().append(getIdsInDeletedRunsSql(getTableInfoIsolationScheme())).RP());
    }

    /** SELECT of the Ids in a run-dependent table whose run is marked deleted */
    private static SQLFragment getIdsInDeletedRunsSql(TableInfo runDependent)
    {
        return new SQLFragment()
                .SELECT().unsafeAppend("Id")
                .FROM().append(runDependent)
                .WHERE().unsafeAppend("RunId").IN().LP()
                .SELECT().unsafeAppend("Id")
                .FROM().append(getTableInfoRuns())
                .WHERE().unsafeAppend("Deleted = ?", true).RP();
    }

    private static void deleteDriftTimePredictionSettingsDependent(TableInfo tableInfo)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().unsafeAppend("DriftTimePredictionSettingsId").IN().LP().append(getIdsInDeletedRunsSql(getTableInfoDriftTimePredictionSettings())).RP());
    }

    private static void deleteListDefinitionIdDependent(TableInfo tableInfo)
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(tableInfo)
                .WHERE().unsafeAppend("ListDefinitionId").IN().LP().append(getIdsInDeletedRunsSql(getTableInfoListDefinition())).RP());
    }

    private static void deleteListDependent()
    {
        execute(new SQLFragment()
                .DELETE_FROM().append(getTableInfoListItemValue())
                .WHERE().unsafeAppend("ListItemId").IN().LP()
                .SELECT().unsafeAppend("Id")
                .FROM().append(getTableInfoListItem())
                .WHERE().unsafeAppend("ListDefinitionId").IN().LP().append(getIdsInDeletedRunsSql(getTableInfoListDefinition())).RP()
                .RP());
        deleteListDefinitionIdDependent(getTableInfoListItem());
        deleteListDefinitionIdDependent(getTableInfoListColumnDefinition());
        deleteRunDependent(getTableInfoListDefinition());
    }

    private static void execute(SQLFragment sql)
    {
        new SqlExecutor(getSchema()).execute(sql);
    }

    public static void deleteiRTscales(Container c)
    {
        // Check every iRT scale in the container to see if we can delete that scale. This is brute force, but
        // it avoids a situation seen during development in which a Work In Progress bug caused a broken reference to iRTScale from a run,
        // which resulted in an undeleteable container.
        for (Integer scaleId : getIrtScaleIds(c))
        {
            // Only delete if no runs still reference this iRT scale
            if (!(new TableSelector(getTableInfoRuns(), new SimpleFilter(FieldKey.fromParts("iRTScaleId"), scaleId), null).exists()))
            {
                Table.delete(getTableInfoiRTPeptide(), new SimpleFilter(FieldKey.fromParts("iRTScaleId"), scaleId));
                Table.delete(getTableInfoiRTScale(), new SimpleFilter(FieldKey.fromParts("id"), scaleId));
            }
        }
    }

    public static List<Integer> getIrtScaleIds(Container c)
    {
        SimpleFilter conFil = SimpleFilter.createContainerFilter(c);
        return new TableSelector(TargetedMSManager.getTableInfoiRTScale().getColumn(FieldKey.fromParts("id")), conFil , null).getArrayList(Integer.class);
    }

    // return the ModuleProperty value for "TARGETED_MS_FOLDER_TYPE"
    public static TargetedMSService.FolderType getFolderType(Container c)
    {
        TargetedMSModule targetedMSModule = null;
        for (Module m : c.getActiveModules())
        {
            if (m instanceof TargetedMSModule tm)
            {
                targetedMSModule = tm;
            }
        }
        if (targetedMSModule == null)
        {
            return null; // no TargetedMS module found - do nothing
        }
        ModuleProperty moduleProperty = targetedMSModule.getModuleProperties().get(FOLDER_TYPE_PROP_NAME);
        String svalue = moduleProperty.getValueContainerSpecific(c);
        try
        {
            return TargetedMSService.FolderType.valueOf(svalue);
        }
        catch (IllegalArgumentException e)
        {
            // return undefined if the string does not match any type
            return TargetedMSService.FolderType.Undefined;
        }
    }

    public static boolean isLibraryFolder(Container container)
    {
        var folderType = getFolderType(container);
        return LibraryProtein == folderType || Library == folderType;
    }

    public static void renameRun(long runId, String newDescription, User user) throws BatchValidationException
    {
        if (newDescription == null || newDescription.isEmpty())
            return;

        try (DbScope.Transaction t = getSchema().getScope().ensureTransaction())
        {
            new SqlExecutor(getSchema()).execute(new SQLFragment()
                    .UPDATE().append(getTableInfoRuns())
                    .SET().unsafeAppend("Description = ?", newDescription)
                    .WHERE().unsafeAppend("Id = ?", runId));
            TargetedMSRun run = getRun(runId);
            if (run != null)
            {
                // Keep the experiment run wrapper in sync
                ExpRun expRun = ExperimentService.get().getExpRun(run.getExperimentRunLSID());
                if (expRun != null)
                {
                    expRun.setName(newDescription);
                    expRun.save(user);
                }
            }
            t.commit();
        }
    }

    /** @return the sample file if it has already been imported in the container */
    @Nullable
    public static Replicate getReplicate(long replicateId, Container container)
    {
        SQLFragment sql = new SQLFragment("SELECT rep.* FROM ");
        sql.append(getTableInfoReplicate(), "rep");
        sql.append(", ");
        sql.append(getTableInfoRuns(), "r");
        sql.append( " WHERE r.Id = rep.RunId AND rep.Id = ? AND r.Container = ? ");
        sql.add(replicateId);
        sql.add(container);
        return new SqlSelector(getSchema(), sql).getObject(Replicate.class);
    }

    /** @return the sample file if it has already been imported in the container */
    public static List<SampleFile> getSampleFile(String filePath, Date acquiredTime, Container container)
    {
        return getSampleFile(filePath, acquiredTime, container, true);
    }

    /** @return the sample file if it has already been imported in the container */
    @Nullable
    public static SampleFile getSampleFile(long id, Container container)
    {
        List<SampleFile> matches = getSampleFiles(container, new SQLFragment("sf.Id = ?", id));
        if (matches.size() > 1)
        {
            throw new IllegalStateException("More than one SampleFile for Id " + id);
        }
        return matches.isEmpty() ? null : matches.getFirst();
    }

    public static List<SampleFile> getSampleFiles(Container container, @Nullable SQLFragment whereClause)
    {
        SQLFragment sql = new SQLFragment("SELECT sf.*, CASE WHEN x.Id IS NOT NULL THEN ? ELSE ? END AS IgnoreForAllMetric, COALESCE(gs.RowId, 0) AS GuideSetId  FROM ");
        sql.add(true);
        sql.add(false);
        sql.append(getTableInfoSampleFile(), "sf");
        sql.append("\n INNER JOIN  ");
        sql.append(getTableInfoReplicate(), "rep");
        sql.append("\n ON sf.ReplicateId = rep.Id INNER JOIN ");
        sql.append(getTableInfoRuns(), "r");
        sql.append("\n ON rep.RunId = r.Id AND r.Container = ? LEFT JOIN ");
        sql.add(container);
        sql.append(getTableInfoQCMetricExclusion(), "x");
        sql.append("\n ON x.MetricId IS NULL AND x.ReplicateId = rep.Id LEFT JOIN (SELECT g.*, ");
        sql.append(GuideSetTable.getReferenceEndSql("g"));
        sql.append(" AS ReferenceEnd FROM ");
        sql.append(getTableInfoGuideSet(), "g");
        sql.append(" WHERE g.Container = ?) gs ");
        sql.add(container);
        sql.append("\n ON ((sf.AcquiredTime >= gs.TrainingStart AND sf.AcquiredTime < gs.ReferenceEnd) OR (sf.AcquiredTime >= gs.TrainingStart AND gs.ReferenceEnd IS NULL))");

        if (whereClause != null)
        {
            sql.append("\nWHERE ");
            sql.append(whereClause);
        }
        return new SqlSelector(getSchema(), sql).getArrayList(SampleFile.class);
    }

    /**
     * @return a list of sample files that have the same name and acquired time as the given sample file.
     * The full file path is used instead of just the file name if the acquired time of the given sample file is null
     */
    public static List<SampleFile> getMatchingSampleFiles(@NotNull SampleFile sampleFile, Container container)
    {
        if(sampleFile.getAcquiredTime() != null)
        {
            // Issue 38270. A file may have been imported from a different path in a previous document.  
            // If SampleFile has an acquired time check for a file with same name and acquired time.
            String filePath = sampleFile.getFilePath();
            String fileName = FilenameUtils.getName(filePath);
            if(!StringUtils.isBlank(fileName) && fileName.length() < filePath.length())
            {
                fileName = filePath.substring(filePath.indexOf(fileName) - 1); // Include the separator char
            }
            return getSampleFile(fileName, sampleFile.getAcquiredTime(), container, false);
        }
        else
        {
            return getSampleFile(sampleFile.getFilePath(), sampleFile.getAcquiredTime(), container);
        }
    }

    private static List<SampleFile> getSampleFile(String filePath, Date acquiredTime, Container container, boolean fullPath)
    {
        SQLFragment sql = new SQLFragment();
        if(fullPath)
        {
            sql.append(" sf.FilePath = ? ");
            sql.add(filePath);
        }
        else
        {
            sql.append(" sf.FilePath LIKE ? ");
            sql.add("%" + getSqlDialect().encodeLikeOpSearchString(filePath));
        }
        if(acquiredTime == null)
            sql.append(" AND sf.AcquiredTime IS NULL");
        else
        {
            sql.append(" AND sf.AcquiredTime = ?");
            sql.add(acquiredTime);
        }
        return getSampleFiles(container, sql);
    }

    public Map<String, Object> getAutoQCPingMap(Container container)
    {
        AutoQCPingData data = getAutoQCPingData(container);
        return data != null ? data.toMap() : null;
    }

    public AutoQCPingData getAutoQCPingData(Container container)
    {
        TableInfo table = TargetedMSManager.getTableInfoAutoQCPing();
        return new TableSelector(table, SimpleFilter.createContainerFilter(container), null).getObject(AutoQCPingData.class);
    }

    // return the ModuleProperty value for "AUTO_QC_PING_TIMEOUT"
    public int getAutoQCPingTimeout(Container container)
    {
        int timeoutValue = 15;

        try
        {
            timeoutValue = Integer.parseInt(ModuleLoader.getInstance().getModule(TargetedMSModule.class)
                    .AUTO_QC_PING_TIMEOUT_PROPERTY.getEffectiveValue(container));
        }
        catch (NumberFormatException e)
        {
            // noop, stick with the default value for the timeout setting
        }

        return timeoutValue;
    }

    public static Map<String, Map<String, Double>> getClustergrammerQuery(User user, Container container, Long[] rowIds)
    {
        //Set column names
        String intensityColumnName = "Area";
        String rowHeadingColumnName = "ProteinName";

        String rowIdList = Arrays.stream(rowIds).filter(Objects::nonNull).map(String::valueOf).collect(Collectors.joining(", "));
        if (rowIdList.isEmpty())
            return new HashMap<>();

        //TODO: This query will be replaced once Skyline Updates are ready
        String sql = "SELECT\n" +
                "    SUM(TotalArea) AS " + intensityColumnName + ",\n" +
                "    SampleFileId.SampleName AS SampleName,\n" +
                "    PrecursorId.PeptideId.PeptideGroupId.Label AS " + rowHeadingColumnName + "\n" +
                "FROM \n" +
                "    PrecursorChromInfo pci, targetedms.targetedmsruns r\n" +
                "WHERE\n" +
                "    PrecursorId.PeptideId.PeptideGroupId.RunId = r.File.Id AND r.RowId IN (" + rowIdList + ")\n" +
                "GROUP BY\n" +
                "    SampleFileId.SampleName,\n" +
                "    PrecursorId.PeptideId.PeptideGroupId.Label\n" +
                "PIVOT " + intensityColumnName + " By SampleName";

        QueryDefinition qdef = QueryService.get().createQueryDef(user, container, SchemaKey.fromString(getSchema().getQuerySchemaName()), "ClustergrammerHeatMap");
        qdef.setSql(sql);
        qdef.setIsHidden(true);
        qdef.setIsTemporary(true);

        List<QueryException> errors = new ArrayList<>();
        TableInfo table = qdef.getTable(errors, true);

        Map<String, Map<String, Double>> intensities = new HashMap<>();

        for (Map<String, Object> rowMap:new TableSelector(table).getMapArray())
        {
            List <ColumnInfo> columns = table.getColumns();

            List<Double> values = new ArrayList<>();

            for(ColumnInfo column : columns)
            {
                //Skip pivot column and row name column
                String colName = column.getName();
                if (colName.compareToIgnoreCase(intensityColumnName) == 0 || colName.compareToIgnoreCase(rowHeadingColumnName) == 0)
                    continue;

                Double value = getValue(column.getValue(rowMap));
                if (value != null)
                {
                    values.add(value);
                }
            }

            double[] primitiveValues = new double[values.size()];
            int index = 0;
            for (Double value : values)
            {
                primitiveValues[index++] = value.doubleValue();
            }

            MathStat stats = StatsService.get().getStats(primitiveValues);

            String proteinName = (String)rowMap.get(rowHeadingColumnName);
            Map<String, Double> intensityMap = new TreeMap<>();
            boolean hasValue = false;
            for(ColumnInfo column : columns)
            {
                String colName = column.getName();
                if (colName.compareToIgnoreCase(intensityColumnName) == 0 || colName.compareToIgnoreCase(rowHeadingColumnName) == 0)
                    continue;

                String sampleName = column.getLabel();

                Double value = getValue(column.getValue(rowMap));
                if (value != null)
                {
                    value = (value.doubleValue() - stats.getMean()) / stats.getStdDev();
                }

                if (value == null || value.isNaN())
                {
                    // Always store a value so that we have consistent rows
                    intensityMap.put(sampleName, null);
                }
                else
                {
                    hasValue = true;
                    intensityMap.put(sampleName, value);
                }
            }

            if (hasValue)
            {
                // Only stash proteins where we were able to calculate at least one value
                intensities.put(proteinName, intensityMap);
            }

        }

        return intensities;
    }

    private static Double getValue(Object o)
    {
        Double value = (Double)JdbcType.DOUBLE.convert(o);
        if (value == null || value == 0.0)
        {
            return null;
        }

        return Math.log(value.doubleValue()) / Math.log(2);
    }

    public static List<QCMetricConfiguration> getAllQCMetricConfigurations(TargetedMSSchema schema)
    {
        return _metricCache.get(schema.getContainer(), schema, null);
    }
    public static List<QCMetricConfiguration> getEnabledQCMetricConfigurations(TargetedMSSchema schema)
    {
        List<QCMetricConfiguration> result = new ArrayList<>();
        for (QCMetricConfiguration metric : getAllQCMetricConfigurations(schema))
        {
            if (metric.getStatus() != QCMetricStatus.Disabled && metric.getStatus() != QCMetricStatus.NoData)
            {
                result.add(metric);
            }
        }
        return Collections.unmodifiableList(result);
    }

    public List<SampleFileInfo> getSampleFileInfos(Container container, User user, Integer sampleFileLimit)
    {
        TargetedMSSchema schema = new TargetedMSSchema(user, container);
        List<QCMetricConfiguration> enabledQCMetricConfigurations = getEnabledQCMetricConfigurations(schema);
        if(!enabledQCMetricConfigurations.isEmpty())
        {
            List<GuideSet> guideSets = TargetedMSManager.getGuideSets(container, user);
            Map<Integer, QCMetricConfiguration> metricMap = enabledQCMetricConfigurations.stream().collect(Collectors.toMap(QCMetricConfiguration::getId, Function.identity()));

            List<RawMetricDataSet> rawMetricDataSets = OutlierGenerator.get().getRawMetricDataSets(schema, enabledQCMetricConfigurations, null, null, Collections.emptyList(), true, false);

            Map<GuideSetKey, GuideSetStats> stats = OutlierGenerator.get().getAllProcessedMetricGuideSets(rawMetricDataSets, guideSets.stream().collect(Collectors.toMap(GuideSet::getRowId, Function.identity())));

            return OutlierGenerator.get().getSampleFiles(rawMetricDataSets, stats, metricMap, schema, sampleFileLimit);
        }
        return Collections.emptyList();
    }

    public static int getMaxTransitionCount(long moleculeId)
    {
        SQLFragment maxTransitionSQL = new SQLFragment("""
                select MAX(c) FROM
                (
                select pci.id, COUNT(DISTINCT tci.Id) AS C FROM\s
                """);
        maxTransitionSQL.append(TargetedMSManager.getTableInfoTransitionChromInfo(), "tci");
        maxTransitionSQL.append(" INNER JOIN \n");
        maxTransitionSQL.append(TargetedMSManager.getTableInfoPrecursorChromInfo(), "pci");
        maxTransitionSQL.append(" ON tci.precursorchrominfoid = pci.id INNER JOIN \n");
        maxTransitionSQL.append(TargetedMSManager.getTableInfoGeneralMoleculeChromInfo(), "gmci");
        maxTransitionSQL.append("""
                 ON pci.generalmoleculechrominfoid = gmci.id\s
                WHERE
                gmci.generalmoleculeid = ?
                GROUP BY pci.id
                ) x
                """);
        maxTransitionSQL.add(moleculeId);

        Integer maxCount = new SqlSelector(getSchema(), maxTransitionSQL).getObject(Integer.class);
        return maxCount != null ? maxCount.intValue() : 0;
    }

    public static int getMaxTransitionCountForPrecursor(long precursorId)
    {
        SQLFragment maxTransitionSQL = new SQLFragment("""
                select MAX(c) FROM
                (
                select pci.id, COUNT(DISTINCT tci.Id) AS C FROM\s
                """);
        maxTransitionSQL.append(TargetedMSManager.getTableInfoTransitionChromInfo(), "tci");
        maxTransitionSQL.append(" INNER JOIN \n");
        maxTransitionSQL.append(TargetedMSManager.getTableInfoPrecursorChromInfo(), "pci");
        maxTransitionSQL.append(" ON tci.precursorchrominfoid = pci.id \n");
        maxTransitionSQL.append("""
                 WHERE pci.precursorid = ?
                GROUP BY pci.id
                ) x
                """);
        maxTransitionSQL.add(precursorId);

        Integer maxCount = new SqlSelector(getSchema(), maxTransitionSQL).getObject(Integer.class);
        return maxCount != null ? maxCount.intValue() : 0;
    }

    public void moveRun(TargetedMSRun run, Container newContainer, String newRunLSID, long newDataRowId, User user)
    {
        // MoveRunsTask.moveRun ensures a transaction
        Container oldContainer = run.getContainer();

        SQLFragment updatePrecChromInfoSql = new SQLFragment("UPDATE ");
        updatePrecChromInfoSql.append(getTableInfoPrecursorChromInfo(), "");
        updatePrecChromInfoSql.append(" SET container = ?").add(newContainer);
        updatePrecChromInfoSql.append(" WHERE sampleFileId IN (");
        updatePrecChromInfoSql.append(" SELECT sf.Id FROM ").append(getTableInfoSampleFile(), "sf");
        updatePrecChromInfoSql.append(" INNER JOIN ").append(getTableInfoReplicate(), "rep").append(" ON rep.Id = sf.ReplicateId");
        updatePrecChromInfoSql.append(" WHERE rep.runId = ?").add(run.getId());
        updatePrecChromInfoSql.append(" )");

        new SqlExecutor(getSchema()).execute(updatePrecChromInfoSql);

        SQLFragment updateSampleFileChromInfoSql = new SQLFragment("UPDATE ");
        updateSampleFileChromInfoSql.append(getTableInfoSampleFileChromInfo(), "");
        updateSampleFileChromInfoSql.append(" SET container = ?").add(newContainer);
        updateSampleFileChromInfoSql.append(" WHERE sampleFileId IN (");
        updateSampleFileChromInfoSql.append(" SELECT sf.Id FROM ").append(getTableInfoSampleFile(), "sf");
        updateSampleFileChromInfoSql.append(" INNER JOIN ").append(getTableInfoReplicate(), "rep").append(" ON rep.Id = sf.ReplicateId");
        updateSampleFileChromInfoSql.append(" WHERE rep.runId = ?").add(run.getId());
        updateSampleFileChromInfoSql.append(" )");

        new SqlExecutor(getSchema()).execute(updateSampleFileChromInfoSql);

        run.setExperimentRunLSID(newRunLSID);
        run.setDataId(newDataRowId);
        run.setContainer(newContainer);
        updateRun(run, user);

        // Clear caches for both source and destination containers
        if (oldContainer != null)
            clearQCMetricCache(oldContainer, true);
        clearQCMetricCache(newContainer, true);
    }

    private static void addParentRunsToChain(ArrayDeque<Long> chainRowIds, Map<Long, Long> replacedByMap, Long rowId)
    {
        // add all runs rowIds up the chain to the end of the list, recursively
        var replacedBy = replacedByMap.get(rowId);
        int originalSize = chainRowIds.size();
        if (replacedBy != null)
        {
            if (!chainRowIds.contains(rowId))
                chainRowIds.addLast(rowId);
            if (!chainRowIds.contains(replacedBy))
                chainRowIds.addLast(replacedBy);

            if (chainRowIds.size() != originalSize)
            {
                addParentRunsToChain(chainRowIds, replacedByMap, replacedBy);
            }
        }
    }

    private static void addChildRunsToChain(ArrayDeque<Long> chainRowIds, Map<Long, Long> replacesMap, Long rowId)
    {
        // add all runs rowIds down the chain to the front of the list, recursively
        var replaces = replacesMap.get(rowId);
        int originalSize = chainRowIds.size();
        if (replaces != null)
        {
            if (!chainRowIds.contains(rowId))
                chainRowIds.addFirst(rowId);
            if (!chainRowIds.contains(replaces))
                chainRowIds.addFirst(replaces);

            if (chainRowIds.size() != originalSize)
            {
                addChildRunsToChain(chainRowIds, replacesMap, replaces);
            }
        }
    }

    public static Collection<Long> getLinkedVersions(User u, Container c, Collection<Long> selectedRowIds, Collection<Long> linkedRowIds)
    {
        return getLinkedVersions(new TargetedMSSchema(u, c), selectedRowIds, linkedRowIds);
    }

    public static Collection<Long> getLinkedVersions(@NotNull TargetedMSSchema schema, Collection<Long> selectedRowIds, Collection<Long> linkedRowIds)
    {
        Set<Long> result = new HashSet<>(linkedRowIds);
        //get related/linked RowIds from TargetedMSRuns table

        //create a filter for non-null ReplacedByRun value
        SimpleFilter filter = new SimpleFilter(FieldKey.fromString("ReplacedByRun"), null, CompareType.NONBLANK);

        //create a set of column names with RowId and ReplacedByRun, a pair representing a parent child relationship between any two documents
        Set<String> idColumnNames = new LinkedHashSet<>();
        idColumnNames.add("RowId"); //RowId is parent or original document's rowid
        idColumnNames.add("ReplacedByRun");//ReplacedByRun is child or modified document's rowid

        TableInfo runsTable = schema.getTableOrThrow(TargetedMSSchema.TABLE_TARGETED_MS_RUNS);
        TableSelector selector = new TableSelector(runsTable, idColumnNames, filter, null);

        //get RowId -> ReplacedByRun key value pairs and also populate the opposite direction to get ReplacedByRun -> RowId
        Map<Long, Long> replacedByMap = new LongHashMap<>();
        selector.forEach(rs -> replacedByMap.put(rs.getLong(1), rs.getLong(2)));
        Map<Long, Long> replacesMap = new LongHashMap<>();
        for (Map.Entry<Long, Long> entry : replacedByMap.entrySet())
            replacesMap.put(entry.getValue(), entry.getKey());

        //get full chain for the selected runs to be added to the linkedRowIds list
        for (var rowId : selectedRowIds)
        {
            ArrayDeque<Long> chainRowIds = new ArrayDeque<>();
            addParentRunsToChain(chainRowIds, replacedByMap, rowId);
            addChildRunsToChain(chainRowIds, replacesMap, rowId);

            result.addAll(chainRowIds);
        }

        return result;
    }

    public List<String> getReplicateSubgroupNames(User user, Container container, @NotNull GeneralMolecule<?, ?> molecule)
    {
        UserSchema userSchema = QueryService.get().getUserSchema(user, container, "targetedms");
        TableInfo tableInfo = userSchema.getTableOrThrow("pharmacokinetics");

        SQLFragment sqlFragment = new SQLFragment();
        sqlFragment.append("SELECT DISTINCT(COALESCE(p.SubGroup, 'NA')) FROM ");
        sqlFragment.append(tableInfo, "p");
        sqlFragment.append(" WHERE p.MoleculeId = ? ");
        sqlFragment.add(Long.toString(molecule.getId()));

        String[] sampleGroupNames = new SqlSelector(TargetedMSSchema.getSchema(), sqlFragment).getArray(String.class);
        Arrays.sort(sampleGroupNames);
        return Arrays.asList(sampleGroupNames);
    }

    public static boolean containerHasSmallMolecules(Container container)
    {
        return new SqlSelector(TargetedMSManager.getSchema(), new SQLFragment("SELECT Id FROM ", container, false).append(TargetedMSManager.getTableInfoRuns(), "r").append(" WHERE SmallMoleculeCount > 0 AND Container = ? AND Deleted = ?")).exists();
    }

    public static boolean containerHasPeptides(Container container)
    {
        return new SqlSelector(TargetedMSManager.getSchema(), new SQLFragment("SELECT Id FROM ", container, false).append(TargetedMSManager.getTableInfoRuns(), "r").append(" WHERE PeptideCount > 0 AND Container = ? AND Deleted = ?")).exists();
    }

    public static boolean containerHasMoleculeGroups(Container container)
    {
        return new SqlSelector(TargetedMSManager.getSchema(), new SQLFragment("SELECT Id FROM ", container, false).append(TargetedMSManager.getTableInfoRuns(), "r").append(" WHERE MoleculeGroupCount > 0 AND Container = ? AND Deleted = ?")).exists();
    }

    public static boolean containerHasProteins(Container container)
    {
        return new SqlSelector(TargetedMSManager.getSchema(), new SQLFragment("SELECT Id FROM ", container, false).append(TargetedMSManager.getTableInfoRuns(), "r").append(" WHERE ProteinCount > 0 AND Container = ? AND Deleted = ?")).exists();
    }

    public static boolean containerHasCalibrationCurves(Container container)
    {
        return new SqlSelector(TargetedMSManager.getSchema(), new SQLFragment("SELECT Id FROM ", container, false).append(TargetedMSManager.getTableInfoRuns(), "r").append(" WHERE CalibrationCurveCount > 0 AND Container = ? AND Deleted = ?")).exists();
    }

    public static boolean containerHasLists(Container container)
    {
        return new SqlSelector(TargetedMSManager.getSchema(), new SQLFragment("SELECT Id FROM ", container, false).append(TargetedMSManager.getTableInfoRuns(), "r").append(" WHERE ListCount > 0 AND Container = ? AND Deleted = ?")).exists();
    }

    public static boolean containerHasDocVersions(Container container)
    {
        ExperimentService svc = ExperimentService.get();
        return new SqlSelector(svc.getSchema(), new SQLFragment("SELECT r.rowId FROM ", Boolean.FALSE, container )
                .append(svc.getTinfoExperimentRun(), "r")
                .append(" INNER JOIN ").append(TargetedMSManager.getTableInfoRuns(), "tRuns")
                .append(" ON (tRuns.ExperimentRunLSID = r.lsid AND tRuns.Deleted = ?)")
                .append(" WHERE r.Container = ? AND r.ReplacedByRunId IS NOT NULL")).exists();
    }

    public static void updateModifiedAreaProportions(@Nullable Logger log, @NotNull TargetedMSRun run)
    {
        final String suffix = StringUtilsLabKey.getPaddedUniquifier(9);
        final String precursorGroupingsTableName = getSqlDialect().getTempTablePrefix() + "PrecursorGroupings" + suffix;
        final String moleculeGroupingsTableName = getSqlDialect().getTempTablePrefix() + "MoleculeGroupings" + suffix;
        final String areasTableName = getSqlDialect().getTempTablePrefix() +  "Areas" + suffix;

        if (log != null)
        {
            log.info("Creating and populating temp tables for Proportion values");
        }

        // Create temp tables to help make the rollups efficient
        SqlExecutor executor = new SqlExecutor(getSchema());
        SQLFragment createTemp = SQLFragment.unsafe("CREATE ").append(getSqlDialect().getTempTableKeywordAsSql()).unsafeAppend(" TABLE ");
        executor.execute(new SQLFragment(createTemp).appendIdentifier(precursorGroupingsTableName).unsafeAppend("(Grouping VARCHAR(300), PrecursorId BIGINT, PeptideGroupId BIGINT)"));
        executor.execute(new SQLFragment(createTemp).appendIdentifier(moleculeGroupingsTableName).unsafeAppend("(Grouping VARCHAR(300), GeneralMoleculeId BIGINT, PeptideGroupId BIGINT)"));
        executor.execute(new SQLFragment(createTemp).appendIdentifier(areasTableName).unsafeAppend("(Grouping VARCHAR(300), PeptideGroupId BIGINT, SampleFileId BIGINT, Area REAL)"));

        // Populate the temp tables
        SQLFragment precursorGroupingsSQL = new SQLFragment("INSERT INTO ").append(precursorGroupingsTableName).append("(Grouping, PrecursorId, PeptideGroupId)\n")
                .append("SELECT DISTINCT COALESCE(gm.AttributeGroupId, p.Sequence, m.CustomIonName, m.IonFormula) AS Grouping, gp.Id, gm.PeptideGroupId \n")
                .append(" FROM ").append(getTableInfoGeneralPrecursor(), "gp").append(" INNER JOIN \n")
                .append(getTableInfoGeneralMolecule(), "gm").append(" ON gp.GeneralMoleculeId = gm.Id LEFT OUTER JOIN \n")
                .append(getTableInfoMolecule(), "m").append(" ON gm.Id = m.Id LEFT OUTER JOIN \n").append(getTableInfoPeptide(), "p")
                .append(" ON p.id = gp.generalmoleculeid");
        precursorGroupingsSQL.append(" INNER JOIN \n")
                .append(getTableInfoPeptideGroup(), "pg").append(" ON pg.Id = gm.peptideGroupId AND pg.RunId = ? \n");
        precursorGroupingsSQL.add(run.getId());
        executor.execute(precursorGroupingsSQL);

        executor.execute(new SQLFragment("INSERT INTO ").append(moleculeGroupingsTableName).append("(Grouping, GeneralMoleculeId, PeptideGroupId)\n")
                .append("SELECT DISTINCT g.grouping, gp.GeneralMoleculeId, g.PeptideGroupId FROM \n")
                .append(precursorGroupingsTableName).append(" g INNER JOIN \n")
                .append(getTableInfoGeneralPrecursor(), "gp").append(" ON gp.Id = g.PrecursorId"));

        executor.execute(new SQLFragment("INSERT INTO ").append(areasTableName).append("(Grouping, SampleFileId, PeptideGroupId, Area)\n")
                .append("SELECT g.Grouping, pci.SampleFileId, g.PeptideGroupId, SUM(pci.TotalArea) AS Area FROM \n")
                .append(getTableInfoPrecursorChromInfo(), "pci").append(" INNER JOIN \n")
                .append(precursorGroupingsTableName).append(" g ON pci.PrecursorId = g.PrecursorId \n")
                .append("GROUP BY g.grouping, g.PeptideGroupId, pci.SampleFileId"));

        // Add indices to temp tables to make them faster to use
        executor.execute(SQLFragment.unsafe("CREATE INDEX IDX_PrecursorGroupings ON ").appendIdentifier(precursorGroupingsTableName).unsafeAppend("(PrecursorId, PeptideGroupId, Grouping)"));
        executor.execute(SQLFragment.unsafe("CREATE INDEX IDX_MoleculeGroupings ON ").appendIdentifier(moleculeGroupingsTableName).unsafeAppend("(GeneralMoleculeId, PeptideGroupId, Grouping)"));
        executor.execute(SQLFragment.unsafe("CREATE INDEX IDX_Areas ON ").appendIdentifier(areasTableName).unsafeAppend("(Grouping, PeptideGroupId, SampleFileId)"));

        // Populate the permanent tables
        SQLFragment updatePrecursorSQL = new SQLFragment("UPDATE targetedms.precursorchrominfo SET PrecursorModifiedAreaProportion = \n")
                .append("(SELECT CASE WHEN X.PrecursorAreaInReplicate = 0 THEN NULL ELSE TotalArea / X.PrecursorAreaInReplicate END \n")
                .append("FROM (SELECT Area AS PrecursorAreaInReplicate FROM ").append(areasTableName).append(" a INNER JOIN \n")
                .append(precursorGroupingsTableName).append(" g ON a.grouping = g.grouping AND a.PeptideGroupId = g.PeptideGroupId \n")
                .append("WHERE g.PrecursorId = targetedms.precursorchrominfo.PrecursorId AND \n")
                .append("a.SampleFileId = targetedms.precursorchrominfo.SampleFileId) X) ");
        updatePrecursorSQL.append(" WHERE PrecursorId IN \n")
            .append("(SELECT PrecursorId FROM ").append(precursorGroupingsTableName).append(")");

        if (log != null)
        {
            log.info("Setting PrecursorModifiedAreaProportion values on precursorchrominfo");
        }
        executor.execute(updatePrecursorSQL);

        SQLFragment updateMoleculeSQL = new SQLFragment("UPDATE targetedms.generalmoleculechrominfo SET ModifiedAreaProportion = \n")
                .append("(SELECT CASE WHEN X.MoleculeAreaInReplicate = 0 THEN NULL ELSE \n")
                .append("(SELECT SUM(TotalArea) FROM ").append(getTableInfoPrecursorChromInfo(), "pci")
                .append(" WHERE pci.generalmoleculechrominfoid = targetedms.generalmoleculechrominfo.Id) / X.MoleculeAreaInReplicate END \n")
                .append(" FROM (SELECT SUM(a.Area) AS MoleculeAreaInReplicate FROM ").append(areasTableName)
                .append("\n a INNER JOIN ").append(moleculeGroupingsTableName).append(" g ON a.grouping = g.grouping AND a.PeptideGroupId = g.PeptideGroupId \n")
                .append("WHERE g.GeneralMoleculeId = targetedms.generalmoleculechrominfo.GeneralMoleculeId AND \n")
                .append("a.SampleFileId = targetedms.generalmoleculechrominfo.SampleFileId) X)");
        updateMoleculeSQL.append(" WHERE GeneralMoleculeId IN \n")
            .append("(SELECT GeneralMoleculeId FROM ").append(moleculeGroupingsTableName).append(")");

        if (log != null)
        {
            log.info("Setting ModifiedAreaProportion values on generalmoleculechrominfo");
        }
        executor.execute(updateMoleculeSQL);

        // Drop the temp tables
        if (log != null)
        {
            log.info("Cleaning up temp tables");
        }
        executor.execute(SQLFragment.unsafe("DROP TABLE ").appendIdentifier(precursorGroupingsTableName));
        executor.execute(SQLFragment.unsafe("DROP TABLE ").appendIdentifier(moleculeGroupingsTableName));
        executor.execute(SQLFragment.unsafe("DROP TABLE ").appendIdentifier(areasTableName));
    }

    private static final String PTM_RUN_FILTER_MARKER = "/*RunFilter*/ TRUE";

    /**
     * Pre-compute PTMPercentsGroupedPrepivot results during import and store in PTMPercentsCache.
     * Only populates cache for ExperimentMAM folders.
     * @param replaceExisting when false, a run that already has cache rows is left untouched
     * @return number of cache rows inserted
     */
    public static int populatePTMPercentsGroupedPrepivotCache(@NotNull TargetedMSRun run, @NotNull User user, @NotNull Container container, boolean replaceExisting)
    {
        TableInfo cacheTable = getTableInfoPTMPercentsGroupedPrepivotCache();
        if (replaceExisting)
        {
            new SqlExecutor(getSchema()).execute(
                    new SQLFragment("DELETE FROM ").append(cacheTable).append(" WHERE RunId = ?").add(run.getId()));
        }
        else if (new TableSelector(cacheTable, new SimpleFilter(FieldKey.fromParts("RunId"), run.getId()), null).exists())
        {
            return 0;
        }

        // Only populate cache for ExperimentMAM folders
        if (getFolderType(container) != TargetedMSService.FolderType.ExperimentMAM)
        {
            return 0;
        }

        _log.debug("Populating PTMPercentsGroupedPrepivotCache for run {}", run.getId());

        UserSchema schema = QueryService.get().getUserSchema(user, container, TargetedMSSchema.SCHEMA_KEY);
        String querySql = Objects.requireNonNull(schema.getQueryDef("PTMPercentsGroupedPrepivot")).getSql();
        if (querySql == null || !querySql.contains(PTM_RUN_FILTER_MARKER))
            throw new IllegalStateException("PTMPercentsGroupedPrepivot.sql is missing " + PTM_RUN_FILTER_MARKER);
        String labkeySql = querySql.replace(PTM_RUN_FILTER_MARKER, "PeptideGroupId.RunId = " + run.getId());

        TableInfo tableInfo = QueryService.get().createTable(schema, labkeySql, null, true);

        SQLFragment insertSql = new SQLFragment();
        insertSql.append("INSERT INTO ").append(cacheTable);
        insertSql.append(" (Container, RunId, Modification, TotalPercentModified, PercentModified, MaxPercentModified,");
        insertSql.append(" ModificationCount, Id, PeptideModifiedSequence, Sequence,");
        insertSql.append(" PreviousAA, NextAA, SampleFileId, ReplicateName, AminoAcid, SiteLocation, Location, PeptideGroupId)");
        insertSql.append(" SELECT ?, ?, lk.Modification, lk.TotalPercentModified, lk.PercentModified, lk.MaxPercentModified,");
        insertSql.add(container.getEntityId());
        insertSql.add(run.getId());
        insertSql.append(" lk.ModificationCount, lk.Id, lk.PeptideModifiedSequence, lk.Sequence,");
        insertSql.append(" lk.PreviousAA, lk.NextAA, lk.SampleFileId, lk.ReplicateName, lk.AminoAcid, lk.SiteLocation, lk.Location, lk.PeptideGroupId");
        insertSql.append(" FROM ").append(tableInfo, "lk");
        int rows = new SqlExecutor(getSchema()).execute(insertSql);

        _log.debug("Inserted {} PTMPercentsGroupedPrepivotCache rows for run {}", rows, run.getId());
        return rows;
    }

    /**
     * Returns the Transition Full Scan settings for the given run.  This may be null if the settings were not included
     * in the Skyline document.
     */
    @Nullable
    public static TransitionSettings.FullScanSettings getTransitionFullScanSettings(long runId)
    {
        return new TableSelector(TargetedMSManager.getTableInfoTransitionFullScanSettings(),
                new SimpleFilter(FieldKey.fromParts("runId"), runId), null)
                .getObject(TransitionSettings.FullScanSettings.class);
    }

    private static List<Long> getPredictorsToDelete()
    {
        SQLFragment sql = new SQLFragment("Select Id FROM " + getTableInfoPredictor() + " WHERE " +
                "Id IN (SELECT tps.CePredictorId FROM " + getTableInfoTransitionPredictionSettings() + " tps, " + getTableInfoRuns() + " r WHERE r.Id = tps.RunId AND r.Deleted = ?) " +
                " OR Id IN (SELECT tps.DpPredictorId FROM " + getTableInfoTransitionPredictionSettings() + " tps, " + getTableInfoRuns() + " r WHERE r.Id = tps.RunId AND r.Deleted = ?)").add(true).add(true);

        return new SqlSelector(getSchema(), sql).getArrayList(Long.class);
    }

    private static List<SampleFileChromInfo> getSampleFileChromInfosByName(String traceName, long runId)
    {
        var sql = new SQLFragment(" SELECT sfi.Id, sfi.SampleFileId, sfi.StartTime, sfi.EndTime, sfi.NumPoints," +
                " sfi.UncompressedSize, sfi.ChromatogramFormat, sfi.ChromatogramOffset, sfi.ChromatogramLength, sfi.TextId" +
                " FROM " + getTableInfoSampleFileChromInfo() + " sfi" +
                " INNER JOIN " + getTableInfoSampleFile() + " sf ON sf.Id = sfi.SampleFileId" +
                " INNER JOIN " + getTableInfoReplicate() + " r ON r.Id = sf.ReplicateId" +
                " INNER JOIN " + getTableInfoRuns() + " rn ON rn.Id = r.RunId" +
                " WHERE TextId = ?" +
                " AND rn.ID = ? ").add(traceName).add(runId);
        return new SqlSelector(getSchema(), sql).getArrayList(SampleFileChromInfo.class);
    }

    public static List<QCTraceMetricValues> calculateTraceMetricValues(List<QCMetricConfiguration> qcMetricConfigurations, TargetedMSRun run)
    {
        List<QCTraceMetricValues> qcTraceMetricValuesList = new ArrayList<>();
        if (!qcMetricConfigurations.isEmpty())
        {
            for (QCMetricConfiguration qcMetricConfiguration : qcMetricConfigurations)
            {
                List<SampleFileChromInfo> sampleFileChromInfos = getSampleFileChromInfosByName(qcMetricConfiguration.getTraceName(), run.getRunId());
                Map<SampleFileChromInfo, Float> valuesToStore = new HashMap<>();

                for (SampleFileChromInfo sampleFileChromInfo : sampleFileChromInfos)
                {
                    Chromatogram chromatogram = sampleFileChromInfo.createChromatogram(run);
                    if (null != chromatogram)
                    {
                        float[] times = chromatogram.getTimes();
                        float[] values = chromatogram.getIntensities(0);

                        if (times.length != values.length)
                        {
                            throw new IllegalStateException("Incorrect values in skyd file for time and intensities for trace - " + sampleFileChromInfo.getTextId());
                        }


                        //first, last, min and mav values between the time frame (trace)

                        Double minTimeValue = qcMetricConfiguration.getMinTimeValue();
                        Double maxTimeValue = qcMetricConfiguration.getMaxTimeValue();
                        Double traceValue = qcMetricConfiguration.getTraceValue();
                        QCMetricConfiguration.TimeValueOption timeValueOption = qcMetricConfiguration.getParsedTimeValueOption();
                        float minValue = Float.MAX_VALUE;
                        float maxValue = -Float.MAX_VALUE;
                        for (int i = 0; i < times.length; i++)
                        {
                            if (timeValueOption == QCMetricConfiguration.TimeValueOption.First)
                            {
                                // first value after the minTimeValue
                                if (minTimeValue != null && times[i] > minTimeValue)
                                {
                                    valuesToStore.put(sampleFileChromInfo, values[i]);
                                    break;
                                }
                                // first value in the trace
                                else if (minTimeValue == null)
                                {
                                    valuesToStore.put(sampleFileChromInfo, values[i]);
                                    break;
                                }
                            }
                            else if (timeValueOption == QCMetricConfiguration.TimeValueOption.Last)
                            {
                                // last value before the maxTimeValue
                                if (maxTimeValue != null && times[i] < maxTimeValue)
                                {
                                    valuesToStore.put(sampleFileChromInfo, values[i]);
                                }
                                // last value in the trace
                                else if (maxTimeValue == null)
                                {
                                    valuesToStore.put(sampleFileChromInfo, values[i]);
                                }
                            }
                            else if (timeValueOption == QCMetricConfiguration.TimeValueOption.Min)
                            {
                                // minValue between minTimeValue and maxTimeValue
                                if (minTimeValue != null && maxTimeValue != null && times[i] >= minTimeValue && times[i] <= maxTimeValue)
                                {
                                    if (values[i] < minValue)
                                    {
                                        minValue = values[i];
                                    }
                                }
                                // minValue between minTimeValue and end of trace
                                else if (minTimeValue != null && maxTimeValue == null && times[i] >= minTimeValue && values[i] < minValue)
                                {
                                    minValue = values[i];
                                }
                                // minValue between start of trace and maxTimeValue
                                else if (minTimeValue == null && maxTimeValue != null && times[i] <= maxTimeValue && values[i] < minValue)
                                {
                                    minValue = values[i];
                                }
                                // minValue in the trace
                                else if (minTimeValue == null && maxTimeValue == null && values[i] < minValue)
                                {
                                    minValue = values[i];
                                }
                            }
                            else if (timeValueOption == QCMetricConfiguration.TimeValueOption.Max)
                            {
                                // maxValue between minTimeValue and maxTimeValue
                                if (minTimeValue != null && maxTimeValue != null && times[i] >= minTimeValue && times[i] <= maxTimeValue)
                                {
                                    if (values[i] > maxValue)
                                    {
                                        maxValue = values[i];
                                    }
                                }
                                // maxValue between minTimeValue and end of trace
                                else if (minTimeValue != null && maxTimeValue == null && times[i] >= minTimeValue && values[i] > maxValue)
                                {
                                    maxValue = values[i];
                                }
                                // maxValue between start of trace and maxTimeValue
                                else if (minTimeValue == null && maxTimeValue != null && times[i] <= maxTimeValue && values[i] > maxValue)
                                {
                                    maxValue = values[i];
                                }
                                // maxValue in the trace
                                else if (minTimeValue == null && maxTimeValue == null && values[i] > maxValue)
                                {
                                    maxValue = values[i];
                                }
                            }

                            else if (traceValue != null && values[i] >= traceValue)
                            {
                                valuesToStore.put(sampleFileChromInfo, times[i]);
                                break;
                            }
                        }

                        // Store Min/Max only if at least one data point matched the time filter
                        if (timeValueOption == QCMetricConfiguration.TimeValueOption.Min && minValue != Float.MAX_VALUE)
                        {
                            valuesToStore.put(sampleFileChromInfo, minValue);
                        }
                        else if (timeValueOption == QCMetricConfiguration.TimeValueOption.Max && maxValue != -Float.MAX_VALUE)
                        {
                            valuesToStore.put(sampleFileChromInfo, maxValue);
                        }
                    }
                }

                if (!valuesToStore.isEmpty())
                {
                    valuesToStore.forEach((key,val) -> {
                        QCTraceMetricValues qcTraceMetricValues = new QCTraceMetricValues();
                        qcTraceMetricValues.setMetric(qcMetricConfiguration.getId());
                        qcTraceMetricValues.setSampleFileId(key.getSampleFileId());
                        qcTraceMetricValues.setValue(val);
                        qcTraceMetricValuesList.add(qcTraceMetricValues);
                    });
                }
            }
        }
        return qcTraceMetricValuesList;
    }

    public static List<QCMetricConfiguration> getTraceMetricConfigurations(Container container, User user)
    {
        return getAllQCMetricConfigurations(new TargetedMSSchema(user, container))
                .stream()
                .filter(qcMetricConfiguration -> qcMetricConfiguration.getTraceName() != null)
                .toList();
    }

    public static List<IKeyword> getKeywords(long sequenceId)
    {
        String qs = "SELECT kw.keywordid, kw.keyword, kw.category, kc.label " +
                "FROM prot.sequences p, prot.annotations a, prot.identifiers pi, targetedms.keywords kw, targetedms.keywordcategories kc " +
                "WHERE p.seqid = ? AND a.seqid = p.seqid AND pi.identid = a.annotident AND kw.keywordid = pi.identifier AND kc.categoryid = kw.category";
        SQLFragment keywordQuery = new SQLFragment();
        keywordQuery.append(qs);
        keywordQuery.add(sequenceId);

        SqlSelector sqlSelector = new SqlSelector(getSchema(), keywordQuery);
        List<IKeyword> keywords = new ArrayList<>();
        sqlSelector.forEach(prot -> keywords.add(new IKeyword(prot.getString("keywordid"),
                prot.getString("category"),
                prot.getString("keyword"),
                prot.getString("label"))));
        return keywords;
    }

    public static Map<String,Object> getQCFolderDateRange(Container container)
    {
        var sql = new SQLFragment("SELECT MIN(sf.AcquiredTime) AS startDate, MAX(sf.AcquiredTime) AS endDate ");
        sql.append(" FROM ").append(getTableInfoSampleFile(), "sf");
        sql.append(" INNER JOIN ").append(getTableInfoReplicate(), "rep").append(" ON sf.ReplicateId = rep.Id ");
        sql.append(" INNER JOIN ").append(getTableInfoRuns(), "r").append(" ON rep.RunId = r.Id ");
        sql.append(" WHERE r.Container = ").appendValue(container);

        return new SqlSelector(getSchema(), sql).getMap();
    }

    /**
     * Invalidate the stored QC metric value cache for this container.
     * Called when underlying data or metric definitions change (e.g., Skyline import/delete, config edits).
     */
    public void clearQCMetricCache(Container container, boolean clearMetricValues)
    {
        getSchema().getScope().addCommitTask(() -> _metricCache.remove(container), DbScope.CommitTaskOption.IMMEDIATE, DbScope.CommitTaskOption.POSTCOMMIT, DbScope.CommitTaskOption.POSTROLLBACK);

        if (clearMetricValues)
        {
            SQLFragment sql = new SQLFragment("DELETE FROM ");
            sql.append(getTableInfoQCMetricCache());
            sql.append(" WHERE Container = ?");
            sql.add(container.getEntityId());
            new SqlExecutor(getSchema()).execute(sql);
        }
    }

    @NotNull
    private QueryUpdateService getNicknameUpdateService(User user, Container container)
    {
        TargetedMSSchema schema = new TargetedMSSchema(user, container);
        TableInfo table = schema.getTableOrThrow(TABLE_INSTRUMENT_NICKNAME);
        return Objects.requireNonNull(table.getUpdateService());
    }

    public static class InstrumentDetails
    {
        @Getter @Setter
        private String instrumentSerialNumber;
        @Getter @Setter
        private String model;

        public InstrumentDetails()
        {
        }
    }

    public static List<InstrumentDetails> getInstrumentDetails(Container container)
    {
        SQLFragment sql = new SQLFragment("SELECT DISTINCT sf.InstrumentSerialNumber, i.Model FROM ");
        sql.append(getTableInfoSampleFile(), "sf");
        sql.append(" INNER JOIN ");
        sql.append(getTableInfoInstrument(), "i");
        sql.append(" ON sf.InstrumentId = i.Id ");
        sql.append(" INNER JOIN ");
        sql.append(getTableInfoReplicate(), "rep");
        sql.append(" ON sf.ReplicateId = rep.Id ");
        sql.append(" INNER JOIN ");
        sql.append(getTableInfoRuns(), "r");
        sql.append(" ON rep.RunId = r.Id ");
        sql.append(" WHERE r.Container = ?");
        sql.add(container);

        return new SqlSelector(getSchema(), sql).getArrayList(InstrumentDetails.class);

    }


    public void deleteNickname(InstrumentNickname name, User user) throws SQLException, BatchValidationException, QueryUpdateServiceException, InvalidKeyException
    {
        getNicknameUpdateService(user, name.getContainer()).
                deleteRows(user, name.getContainer(), Arrays.asList(new CaseInsensitiveHashMap<>(Map.of("id", name.getId()))), null, null);
    }

    public void saveNickname(InstrumentNickname name, User user) throws SQLException, BatchValidationException, QueryUpdateServiceException, InvalidKeyException, DuplicateKeyException
    {
        Map<String, Object> row = new CaseInsensitiveHashMap<>();
        row.put("nickname", name.getNickname());
        row.put("serialNumber", name.getSerialNumber());
        row.put("model", name.getModel());
        BatchValidationException errors = new BatchValidationException();
        if (name.getId() > 0)
        {
            row.put("id", name.getId());
            getNicknameUpdateService(user, name.getContainer()).
                    updateRows(user, name.getContainer(), Arrays.asList(row), Arrays.asList(row), errors, null, null);
        }
        else
        {
            getNicknameUpdateService(user, name.getContainer()).
                    insertRows(user, name.getContainer(), Arrays.asList(row), errors, null, null);
        }
    }

    public static boolean isQCAnnotationTypeShareable(int qcAnnotationTypeId)
    {
        SQLFragment sql = new SQLFragment("SELECT Shareable FROM ");
        sql.append(getTableInfoQCAnnotationType());
        sql.append(" WHERE Id = ?");
        sql.add(qcAnnotationTypeId);

        Boolean isShareable = new SqlSelector(getSchema(), sql).getObject(Boolean.class);
        return isShareable != null && isShareable;
    }
}
