/*
 * Copyright (c) 2015-2026 LabKey Corporation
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
package org.labkey.targetedms.query;

import org.apache.commons.io.FileUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Test;
import org.labkey.api.data.Aggregate;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DataColumn;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.LookupColumn;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.ExperimentUrls;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.query.SamplesSchema;
import org.labkey.api.files.FileContentService;
import org.labkey.api.query.DefaultQueryUpdateService;
import org.labkey.api.query.DetailsURL;
import org.labkey.api.query.ExprColumn;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.InvalidKeyException;
import org.labkey.api.query.QueryForeignKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.query.QueryUpdateServiceException;
import org.labkey.api.security.User;
import org.labkey.api.security.UserPrincipal;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.sql.LabKeySql;
import org.labkey.api.targetedms.TargetedMSService;
import org.labkey.api.util.ContainerContext;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.view.ActionURL;
import org.labkey.api.writer.HtmlWriter;
import org.labkey.targetedms.TargetedMSController;
import org.labkey.targetedms.TargetedMSManager;
import org.labkey.targetedms.TargetedMSRun;
import org.labkey.targetedms.TargetedMSSchema;
import org.labkey.targetedms.data.LazyForeignKey;
import org.labkey.targetedms.datasource.MsDataSourceUtil;
import org.labkey.targetedms.model.InstrumentNickname;
import org.labkey.targetedms.parser.DataSettings;
import org.labkey.targetedms.parser.Instrument;
import org.labkey.targetedms.parser.Replicate;
import org.labkey.targetedms.parser.SampleFile;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.labkey.api.util.DOM.EM;

public class SampleFileTable extends TargetedMSTable
{
    @Nullable
    private final TargetedMSRun _run;

    public static final String SAMPLE_FIELD_KEY = "SampleIdentifier";

    public SampleFileTable(TargetedMSSchema schema, ContainerFilter cf)
    {
        this(schema, cf, null);
    }

    public SampleFileTable(TargetedMSSchema schema, ContainerFilter cf, @Nullable TargetedMSRun run)
    {
        super(TargetedMSManager.getTableInfoSampleFile(), schema, cf, TargetedMSSchema.ContainerJoinType.ReplicateFK);

        _run = run;
        SQLFragment runIdSQL = new SQLFragment("(SELECT r.RunId FROM ").
                append(TargetedMSManager.getTableInfoReplicate(), "r").
                append(" WHERE r.Id = ").append(ExprColumn.STR_TABLE_ALIAS).append(".ReplicateId)");
        addColumn(new ExprColumn(this, "RunId", runIdSQL, JdbcType.INTEGER));

        if (_run != null)
        {
            addCondition(new SQLFragment("ReplicateId IN (SELECT Id FROM ").
                    append(TargetedMSManager.getTableInfoReplicate(), "r").
                    append(" WHERE RunId = ?)").add(_run.getId()), FieldKey.fromParts("ReplicateId"));
        }

        SQLFragment excludedSQL = new SQLFragment("CASE WHEN ReplicateId IN (SELECT ReplicateId FROM ");
        excludedSQL.append(TargetedMSManager.getTableInfoQCMetricExclusion(), "x");
        excludedSQL.append(" WHERE x.MetricId IS NULL) THEN ? ELSE ? END");
        excludedSQL.add(true);
        excludedSQL.add(false);
        ExprColumn excludedColumn = new ExprColumn(this, "Excluded", excludedSQL, JdbcType.BOOLEAN);
        addColumn(excludedColumn);

        addColumn(new InstrumentNicknameColumn(this, schema));

        // Special handling for a sample identifier annotation. Inject it even if this folder doesn't have it configured

        AnnotatedTargetedMSTable.AnnotationSettingForTyping idSetting = new AnnotatedTargetedMSTable.AnnotationSettingForTyping("SampleIdentifier",
                DataSettings.AnnotationType.text.toString(),
                DataSettings.AnnotationType.text.toString(),
                null,
                null);

        Pair<SQLFragment, DataSettings.AnnotationType> p = AnnotatedTargetedMSTable.generateSQL(TargetedMSManager.getTableInfoReplicateAnnotation(), "ReplicateId", "ReplicateId", idSetting, getSqlDialect());

        // Note - keep this COALESCE in sync with the LazyForeignKey SQL below
        SQLFragment sampleIdentifierSQL = new SQLFragment("COALESCE(");
        sampleIdentifierSQL.append(p.first);
        sampleIdentifierSQL.append(", CASE WHEN ");
        sampleIdentifierSQL.append(getSqlDialect().getVarcharLengthFunction());
        sampleIdentifierSQL.append("(");
        sampleIdentifierSQL.append(ExprColumn.STR_TABLE_ALIAS);
        sampleIdentifierSQL.append(".SampleId) > 2 THEN ");
        sampleIdentifierSQL.append(ExprColumn.STR_TABLE_ALIAS);
        sampleIdentifierSQL.append(".SampleId END, ");
        sampleIdentifierSQL.append(ExprColumn.STR_TABLE_ALIAS);
        sampleIdentifierSQL.append(".SampleName)");

        ExprColumn idColumn = new ExprColumn(this, SAMPLE_FIELD_KEY, sampleIdentifierSQL, JdbcType.VARCHAR);
        addColumn(idColumn);

        idColumn.setFk(new LazyForeignKey(() ->
        {
            // Do a query to look across the entire server for samples where the name matches with names from the
            // targetedms.SampleFiles table, as currently filtered by the SampleFileTable (container and/or run)
            SQLFragment sql = new SQLFragment("SELECT DISTINCT m.Container, m.CpasType FROM (\n");
            // DISTINCT collapses the many sample files that share an identifier down to the distinct set, so the
            // planner builds the hash on this small side and scans exp.material once as the probe (instead of
            // hashing and spilling the entire, server-wide material table).
            sql.append("SELECT DISTINCT COALESCE(ra.value, sf.SampleId, sf.SampleName) AS SampleIdentifier FROM \n");
            sql.append(TargetedMSManager.getTableInfoSampleFile(), "sf");
            sql.append(" INNER JOIN \n");
            sql.append(TargetedMSManager.getTableInfoReplicate(), "rep");
            sql.append(" ON (rep.id = sf.ReplicateId) INNER JOIN \n");
            sql.append(TargetedMSManager.getTableInfoRuns(), "r");
            sql.append(" ON (r.id = rep.RunId) LEFT OUTER JOIN\n");
            sql.append(TargetedMSManager.getTableInfoReplicateAnnotation(), "ra");
            sql.append(" ON (ra.name = 'SampleIdentifier' AND ra.ReplicateId = rep.Id) \n");
            sql.append(" WHERE ");
            sql.append(getContainerFilter().getSQLFragment(getSchema(), new SQLFragment("r.Container")));
            sql.append(") X INNER JOIN\n");
            sql.append(ExperimentService.get().getTinfoMaterial(), "m");
            sql.append(" ON m.Name = X.SampleIdentifier");

            Set<Container> matchingContainers = new HashSet<>();
            Set<String> matchingSampleTypeLSIDs = new HashSet<>();

            // Iterate and make sure the user has permission to the target container
            Collection<Map<String, Object>> matches = new SqlSelector(getSchema().getScope(), sql).getMapCollection();
            for (Map<String, Object> match : matches)
            {
                Container c = ContainerManager.getForId((String)match.get("Container"));
                if (c != null && c.hasPermission(getUserSchema().getUser(), ReadPermission.class))
                {
                    matchingContainers.add(c);
                    String sampleTypeLSID = (String)match.get("CpasType");
                    matchingSampleTypeLSIDs.add(sampleTypeLSID);
                }
            }

            if (matchingContainers.size() == 1 && matchingSampleTypeLSIDs.size() == 1)
            {
                Container matchingContainer = matchingContainers.iterator().next();
                ExpSampleType sampleType = SampleTypeService.get().getSampleType(matchingSampleTypeLSIDs.iterator().next());
                if (sampleType != null)
                {
                    ActionURL sampleUrl = PageFlowUtil.urlProvider(ExperimentUrls.class, true).getMaterialDetailsBaseURL(matchingContainer, SAMPLE_FIELD_KEY + "/RowId");
                    DetailsURL url = new DetailsURL(sampleUrl, "rowId", FieldKey.fromParts(SAMPLE_FIELD_KEY, "RowId"));
                    url.setContainerContext(new ContainerContext.FieldKeyContext(FieldKey.fromParts(SAMPLE_FIELD_KEY, "Folder"), true), false);
                    url.setStrictContainerContextEval(true);

                    return new QueryForeignKey.Builder(new SamplesSchema(getUserSchema().getUser(), matchingContainer), null).
                            table(sampleType.getName()).
                            key("Name").
                            url(url).
                            raw(true).
                            build();
                }
            }
            return null;
        }, false));

        ActionURL url = new ActionURL(TargetedMSController.ShowSampleFileAction.class, getContainer());
        Map<String, String> urlParams = new HashMap<>();
        urlParams.put("id", "Id");
        DetailsURL detailsURL = new DetailsURL(url, urlParams);
        setDetailsURL(detailsURL);
        getMutableColumnOrThrow("ReplicateId").setURL(detailsURL);
        getMutableColumnOrThrow("ReplicateId").setFk(new TargetedMSForeignKey(schema, TargetedMSSchema.TABLE_REPLICATE, cf));

        getMutableColumnOrThrow("InstrumentId").setFk(new TargetedMSForeignKey(schema, TargetedMSSchema.TABLE_INSTRUMENT, cf));


        // Add a column to display the file name extracted from the value in the sampleFile.FilePath column
        ExprColumn fileNameCol = new ExprColumn(this, "File", getFileNameSql(), JdbcType.VARCHAR);
        addColumn(fileNameCol);

        var downloadCol = addWrapColumn("Download", getRealTable().getColumn("Id"));
        downloadCol.setKeyField(false);
        downloadCol.setTextAlign("left");
        downloadCol.setDisplayColumnFactory(DownloadLinkColumn::new);

        DetailsURL instrumentURL = new DetailsURL(new ActionURL(TargetedMSController.ShowInstrumentAction.class, getContainer()), Collections.singletonMap("name", "InstrumentNickname"));
        getMutableColumnOrThrow("InstrumentNickname").setURL(instrumentURL);
    }

    /**
     * The closest nickname in scope (folder, then project, then /Shared), falling back to "model - serial number".
     * Uses joins instead of correlated subqueries, which Postgres won't push below a GROUP BY and which inflate its cost
     * estimates enough to make it choose full scans for unrelated joins.
     */
    private static class InstrumentNicknameColumn extends ExprColumn
    {
        private static final String NAME = "InstrumentNickname";
        private static final String INSTRUMENT_ALIAS = "'''~~INSTRUMENT~~'''";
        private static final String NICKNAME_ALIAS = "'''~~NICKNAME~~'''";

        private final TargetedMSSchema _schema;

        private InstrumentNicknameColumn(SampleFileTable parent, TargetedMSSchema schema)
        {
            super(parent, NAME, SQLFragment.unsafe("COALESCE(" + NICKNAME_ALIAS + ".Nickname, " +
                            INSTRUMENT_ALIAS + ".Model || ' - ' || " + STR_TABLE_ALIAS + ".InstrumentSerialNumber, " +
                            "CASE WHEN " + INSTRUMENT_ALIAS + ".Id IS NOT NULL THEN " + STR_TABLE_ALIAS + ".InstrumentSerialNumber END, " +
                            INSTRUMENT_ALIAS + ".Model)"),
                    JdbcType.VARCHAR, parent.getColumn("InstrumentSerialNumber"), parent.getColumn("InstrumentId"));
            _schema = schema;
        }

        private String getInstrumentAlias(String parentAlias)
        {
            return LookupColumn.getTableAlias(parentAlias, "nicknameinstrument", getSqlDialect());
        }

        private String getNicknameAlias(String parentAlias)
        {
            return LookupColumn.getTableAlias(parentAlias, "nickname", getSqlDialect());
        }

        private SQLFragment replaceAliases(SQLFragment sql, String parentAlias)
        {
            SQLFragment result = new SQLFragment(sql);
            result.setSqlUnsafe(sql.getRawSQL()
                    .replace(STR_TABLE_ALIAS, parentAlias)
                    .replace(INSTRUMENT_ALIAS, getInstrumentAlias(parentAlias))
                    .replace(NICKNAME_ALIAS, getNicknameAlias(parentAlias)));
            return result;
        }

        @Override
        public SQLFragment getValueSql(String tableAlias)
        {
            return STR_TABLE_ALIAS.equals(tableAlias) ? super.getValueSql(tableAlias) : replaceAliases(_sql, tableAlias);
        }

        @Override
        public void declareJoins(String parentAlias, Map<String, SQLFragment> map)
        {
            super.declareJoins(parentAlias, map);

            // The nickname join references the instrument join, so it must be added second
            map.computeIfAbsent(getInstrumentAlias(parentAlias), _ -> replaceAliases(SQLFragment.unsafe("\n\tLEFT OUTER JOIN ")
                    .append(TargetedMSManager.getTableInfoInstrument())
                    .unsafeAppend(" " + INSTRUMENT_ALIAS + " ON " + INSTRUMENT_ALIAS + ".Id = " + STR_TABLE_ALIAS + ".InstrumentId"), parentAlias));

            map.computeIfAbsent(getNicknameAlias(parentAlias), _ -> replaceAliases(SQLFragment.unsafe("\n\tLEFT OUTER JOIN (SELECT DISTINCT ON (f.SerialNumber, f.Model) f.SerialNumber, f.Model, f.Nickname FROM ")
                    .append(_schema.getTableOrThrow(TargetedMSSchema.TABLE_INSTRUMENT_NICKNAME, ContainerFilter.Type.CurrentPlusProjectAndShared.create(_schema)), "f")
                    .unsafeAppend(" ORDER BY f.SerialNumber, f.Model, CASE WHEN f.Container = ? THEN 3 WHEN f.Container = ? THEN 2 ELSE 1 END) ",
                            ContainerManager.getSharedContainer(), _schema.getContainer().getProject())
                    .unsafeAppend(NICKNAME_ALIAS + " ON " + INSTRUMENT_ALIAS + ".Id IS NOT NULL" +
                            " AND (" + NICKNAME_ALIAS + ".SerialNumber = " + STR_TABLE_ALIAS + ".InstrumentSerialNumber" +
                            " OR (" + NICKNAME_ALIAS + ".SerialNumber IS NULL AND " + STR_TABLE_ALIAS + ".InstrumentSerialNumber IS NULL))" +
                            " AND (" + NICKNAME_ALIAS + ".Model = " + INSTRUMENT_ALIAS + ".Model" +
                            " OR (" + NICKNAME_ALIAS + ".Model IS NULL AND " + INSTRUMENT_ALIAS + ".Model IS NULL))"), parentAlias));
        }
    }

    @Override
    public List<FieldKey> getDefaultVisibleColumns()
    {
        if (_defaultVisibleColumns == null && _run != null)
        {
            List<FieldKey> defaultCols = new ArrayList<>(Arrays.asList(
                    FieldKey.fromParts("ReplicateId"),
                    FieldKey.fromParts(SAMPLE_FIELD_KEY)
            ));

            // call to the SampleName FK to resolve the ExpSampleType so we can add any custom user defined fields to the default view
            TableInfo sampleLookupTableInfo = getColumn(SAMPLE_FIELD_KEY).getFk().getLookupTableInfo();
            if (sampleLookupTableInfo != null)
            {
                for (DomainProperty property : sampleLookupTableInfo.getDomain().getProperties())
                    defaultCols.add(FieldKey.fromParts(SAMPLE_FIELD_KEY, property.getName()));
            }

            defaultCols.addAll(Arrays.asList(
                    FieldKey.fromParts("File"),
                    FieldKey.fromParts("Download"),
                    FieldKey.fromParts("AcquiredTime"),
                    FieldKey.fromParts("InstrumentNickname")
            ));

            // Find the columns that have values for the run of interest, and include them in the set of columns in the default
            // view. We don't really care what the value is for the columns, just that it exists, so we arbitrarily use
            // MAX as the aggregate.
            List<Aggregate> aggregates = new ArrayList<>();
            aggregates.add(new Aggregate(FieldKey.fromParts("ReplicateId", "CePredictorId"), Aggregate.BaseType.MAX));
            aggregates.add(new Aggregate(FieldKey.fromParts("ReplicateId", "DpPredictorId"), Aggregate.BaseType.MAX));
            aggregates.add(new Aggregate(FieldKey.fromParts("ReplicateId", "SampleType"), Aggregate.BaseType.MAX));
            aggregates.add(new Aggregate(FieldKey.fromParts("ReplicateId", "AnalyteConcentration"), Aggregate.BaseType.MAX));
            aggregates.add(new Aggregate(FieldKey.fromParts("ReplicateId", "SampleDilutionFactor"), Aggregate.BaseType.MAX));

            // Also search for values for any replicate annotations being used in this container
            for (AnnotatedTargetedMSTable.AnnotationSettingForTyping annotation : getUserSchema().getAnnotationSettings("replicate", ContainerFilter.current(getUserSchema())))
            {
                aggregates.add(new Aggregate(FieldKey.fromParts("ReplicateId", annotation.getName()), Aggregate.BaseType.MAX));
            }

            TableSelector ts = new TableSelector(this);
            Map<String, List<Aggregate.Result>> aggValues = ts.getAggregates(aggregates);

            for (Aggregate aggregate: aggregates)
            {
                List<Aggregate.Result> result = aggValues.get(aggregate.getFieldKey().toString());
                if(result != null)
                {
                    Aggregate.Result aggResult = result.getFirst();
                    if (aggResult.getValue() != null)
                    {
                        defaultCols.add(aggResult.getAggregate().getFieldKey());
                    }
                }
            }
            // setDefaultVisibleColumns() will call checkLocked(), however this is just being done lazily for perf (I think) so should be legal
            _defaultVisibleColumns = defaultCols;
        }

        return super.getDefaultVisibleColumns();
    }

    @Override
    public boolean hasPermission(@NotNull UserPrincipal user, @NotNull Class<? extends Permission> perm)
    {
        // only allow delete of targetedms.SampleFile table for QC folder type
        TargetedMSService.FolderType folderType = TargetedMSManager.getFolderType(getContainer());
        boolean allowDelete = folderType == TargetedMSService.FolderType.QC && DeletePermission.class.equals(perm);

        return (ReadPermission.class.equals(perm) || allowDelete) && getContainer().hasPermission(user, perm);
    }

    @Override
    public QueryUpdateService getUpdateService()
    {
        return new DefaultQueryUpdateService(this, getRealTable())
        {
            @Override
            protected Map<String, Object> deleteRow(User user, Container container, Map<String, Object> oldRowMap) throws QueryUpdateServiceException, SQLException, InvalidKeyException
            {
                // Need to cascade the delete
                Object id = oldRowMap.get("id");
                if (id != null)
                {
                    long convertedId = Long.parseLong(id.toString());
                    TargetedMSManager.purgeDeletedSampleFiles(Collections.singletonList(convertedId));
                }
                return super.deleteRow(user, container, oldRowMap);
            }
        };
    }

    private SQLFragment getFileNameSql()
    {
        SqlDialect dialect = TargetedMSManager.getSqlDialect();

        // If FilePath is C:\Project1\RawData\sample001.raw
        // we want sample001.raw
        // Example SQL on Postgres (sf is alias for SampleFile):
        // CASE WHEN sf.FilePath IS NOT NULL AND POSITION('\' IN sf.FilePath) > 0
        //     THEN substr(sf.FilePath, length(sf.FilePath) - POSITION('\' IN  REVERSE(sf.FilePath)) + 2 , length(sf.FilePath))
        //     ELSE sf.FilePath
        //     END
        SQLFragment filePathColSql = new SQLFragment(ExprColumn.STR_TABLE_ALIAS + ".FilePath");
        SQLFragment filePathLengthSql = new SQLFragment(dialect.getVarcharLengthFunction()).append("(").append(filePathColSql).append(")");
        return new SQLFragment("CASE")
                .append(" WHEN ").append(filePathColSql).append(" IS NOT NULL AND ").append(dialect.getStringIndexOfFunction(new SQLFragment("'\\'"), filePathColSql)).append(" > 0")
                .append(" THEN ").append(dialect.getSubstringFunction(
                        filePathColSql,
                        new SQLFragment(filePathLengthSql).append(" - ")
                                .append(dialect.getStringIndexOfFunction(new SQLFragment("'\\'"), new SQLFragment(" REVERSE(").append(filePathColSql)).append(") + 2 ")),
                        filePathLengthSql))
                .append(" ELSE ").append(filePathColSql).append(" END");
    }

    private static class DownloadLinkColumn extends DataColumn
    {
        private final FieldKey _containerFieldKey = FieldKey.fromParts("ReplicateId", "RunId", "Container");

        public DownloadLinkColumn(ColumnInfo col)
        {
            super(col);
        }

        @Override
        public void renderGridCellContents(RenderContext ctx, HtmlWriter out)
        {
            Long sampleFileId = ctx.get(this.getColumnInfo().getFieldKey(), Long.class);
            Container container = ctx.get(_containerFieldKey, Container.class);

            if (sampleFileId != null && container != null)
            {
                SampleFile sampleFile = ReplicateManager.getSampleFile(sampleFileId);

                if(sampleFile != null)
                {
                    MsDataSourceUtil.RawDataInfo downloadInfo = MsDataSourceUtil.getInstance().getDownloadInfo(sampleFile, container);
                    if(downloadInfo != null)
                    {
                        Long dataSize = downloadInfo.getSize();
                        String size = dataSize != null ? FileUtils.byteCountToDisplaySize(dataSize) : "";
                        ExpData expData = downloadInfo.getExpData();
                        String url = expData.getWebDavURL(FileContentService.PathType.full).toString();
                        if (!downloadInfo.isFile())
                        {
                            int idx = url.lastIndexOf('/');
                            url = idx != -1 ? url.substring(0, idx) : url;
                            url = url + "?method=zip&depth=-1&file=" + PageFlowUtil.encode(expData.getName()) + "&zipName=" + PageFlowUtil.encode(expData.getName());
                        }

                        out.write(PageFlowUtil.iconLink("fa fa-download", null).href(url));
                        out.write(HtmlString.NBSP);
                        out.write(size);
                        return;
                    }
                }
            }
            EM("Not available").appendTo(out);
        }

        @Override
        public void addQueryFieldKeys(Set<FieldKey> keys)
        {
            super.addQueryFieldKeys(keys);
            keys.add(_containerFieldKey);
        }

        @Override
        public boolean isFilterable()
        {
            return false;
        }

        @Override
        public boolean isSortable()
        {
            return false;
        }
    }

    public static class TestCase extends AbstractContainerScopingTest
    {
        private static final String FOLDER_NICKNAME = "Folder nickname";
        private static final String PROJECT_NICKNAME = "Project nickname";
        private static final String SHARED_NICKNAME = "Shared nickname";

        // Nicknames in /Shared affect the whole server, so make sure they can't match real instruments
        private final String _model = "Model " + GUID.makeGUID();
        private final String _serial = "Serial " + GUID.makeGUID();

        /** @param sampleName identifies the sample file. The other values are what to expect when viewed from each container */
        private record Case(String sampleName, String fromFolder, String fromProject) {}

        @Test
        public void testInstrumentNickname()
        {
            Container project = createProject("NicknameProject");
            Container folder = createChildContainer(project, "NicknameFolder");
            Container shared = ContainerManager.getSharedContainer();

            // Never committed, so there's nothing to clean up
            try (DbScope.Transaction _ = TargetedMSManager.getSchema().getScope().ensureTransaction())
            {
                TargetedMSRun run = new TargetedMSRun();
                run.setContainer(folder);
                run = Table.insert(getAdmin(), TargetedMSManager.getTableInfoRuns(), run);

                Replicate replicate = new Replicate();
                replicate.setRunId(run.getId());
                replicate.setName("Replicate");
                replicate = Table.insert(getAdmin(), TargetedMSManager.getTableInfoReplicate(), replicate);

                long instrument = insertInstrument(run, _model);
                long noModelInstrument = insertInstrument(run, null);

                insertNickname(shared, "all", _model, SHARED_NICKNAME);
                insertNickname(project, "all", _model, PROJECT_NICKNAME);
                insertNickname(folder, "all", _model, FOLDER_NICKNAME);
                insertNickname(shared, "projectAndShared", _model, SHARED_NICKNAME);
                insertNickname(project, "projectAndShared", _model, PROJECT_NICKNAME);
                insertNickname(shared, "sharedOnly", _model, SHARED_NICKNAME);
                insertNickname(folder, null, _model, FOLDER_NICKNAME);
                insertNickname(project, "noModel", null, PROJECT_NICKNAME);
                insertNickname(project, "noInstrument", null, PROJECT_NICKNAME);
                // Duplicates in the same container must not duplicate the sample file
                insertNickname(project, "duplicate", _model, PROJECT_NICKNAME);
                insertNickname(project, "duplicate", _model, PROJECT_NICKNAME);

                for (String serial : List.of("all", "projectAndShared", "sharedOnly", "duplicate", "noNickname"))
                    insertSampleFile(replicate, serial, instrument, serial);
                insertSampleFile(replicate, "noSerial", instrument, null);
                insertSampleFile(replicate, "noModel", noModelInstrument, "noModel");
                insertSampleFile(replicate, "noModelOrNickname", noModelInstrument, "noModelOrNickname");
                insertSampleFile(replicate, "noInstrument", null, "noInstrument");

                List<Case> cases = List.of(
                        new Case("all", FOLDER_NICKNAME, PROJECT_NICKNAME),
                        new Case("projectAndShared", PROJECT_NICKNAME, PROJECT_NICKNAME),
                        new Case("sharedOnly", SHARED_NICKNAME, SHARED_NICKNAME),
                        new Case("duplicate", PROJECT_NICKNAME, PROJECT_NICKNAME),
                        new Case("noNickname", _model + " - " + serial("noNickname"), _model + " - " + serial("noNickname")),
                        new Case("noSerial", FOLDER_NICKNAME, _model),
                        new Case("noModel", PROJECT_NICKNAME, PROJECT_NICKNAME),
                        new Case("noModelOrNickname", serial("noModelOrNickname"), serial("noModelOrNickname")),
                        new Case("noInstrument", null, null));

                Map<String, String> fromFolder = new HashMap<>();
                Map<String, String> fromProject = new HashMap<>();
                cases.forEach(c -> {
                    fromFolder.put(c.sampleName(), c.fromFolder());
                    fromProject.put(c.sampleName(), c.fromProject());
                });
                verifyNicknames(folder, run, fromFolder);
                verifyNicknames(project, run, fromProject);
            }
        }

        private void verifyNicknames(Container viewedFrom, TargetedMSRun run, Map<String, String> expected)
        {
            TargetedMSSchema schema = new TargetedMSSchema(getAdmin(), viewedFrom);
            TableInfo table = schema.getTableOrThrow(TargetedMSSchema.TABLE_SAMPLE_FILE, ContainerFilter.Type.AllFolders.create(schema));
            SimpleFilter runFilter = new SimpleFilter(FieldKey.fromParts("RunId"), run.getId());
            Set<String> columns = Set.of("SampleName", InstrumentNicknameColumn.NAME);

            Map<String, String> actual = new HashMap<>();
            Collection<Map<String, Object>> rows = new TableSelector(table, columns, runFilter, null).getMapCollection();
            rows.forEach(row -> actual.put((String) row.get("SampleName"), (String) row.get(InstrumentNicknameColumn.NAME)));
            assertEquals("Wrong nicknames from " + viewedFrom.getPath(), expected, actual);
            assertEquals("Duplicate rows from " + viewedFrom.getPath(), expected.size(), rows.size());

            // Filter and aggregate through LabKey SQL, like the instrument utilization queries
            for (String nickname : new HashSet<>(expected.values()))
            {
                if (nickname == null)
                    continue;
                String sql = "SELECT N FROM (SELECT InstrumentNickname, COUNT(*) AS N FROM SampleFile[ContainerFilter='AllFolders'] WHERE RunId = " + run.getId() +
                        " GROUP BY InstrumentNickname) X WHERE InstrumentNickname = " + LabKeySql.quoteString(nickname);
                assertEquals("Wrong count for " + nickname + " from " + viewedFrom.getPath(),
                        Integer.valueOf(Collections.frequency(expected.values(), nickname)),
                        QueryService.get().getSelectBuilder(schema, sql).buildSqlSelector().getObject(Integer.class));
            }
        }

        private String serial(@Nullable String suffix)
        {
            return suffix == null ? null : _serial + suffix;
        }

        private long insertInstrument(TargetedMSRun run, @Nullable String model)
        {
            Instrument instrument = new Instrument();
            instrument.setRunId(run.getId());
            instrument.setModel(model);
            return Table.insert(getAdmin(), TargetedMSManager.getTableInfoInstrument(), instrument).getId();
        }

        private void insertNickname(Container c, @Nullable String serial, @Nullable String model, String nickname)
        {
            InstrumentNickname name = new InstrumentNickname();
            name.setContainer(c);
            name.setSerialNumber(serial(serial));
            name.setModel(model);
            name.setNickname(nickname);
            Table.insert(getAdmin(), TargetedMSManager.getTableInfoInstrumentNickname(), name);
        }

        private void insertSampleFile(Replicate replicate, String sampleName, @Nullable Long instrumentId, @Nullable String serial)
        {
            SampleFile file = new SampleFile();
            file.setReplicateId(replicate.getId());
            file.setSampleName(sampleName);
            file.setFilePath(sampleName + ".raw");
            file.setInstrumentId(instrumentId);
            file.setInstrumentSerialNumber(serial(serial));
            Table.insert(getAdmin(), TargetedMSManager.getTableInfoSampleFile(), file);
        }
    }
}
