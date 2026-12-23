/*
 * Copyright (c) 2019-2026 LabKey Corporation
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

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.TableInfo;
import org.labkey.api.module.Module;
import org.labkey.api.query.DefaultSchema;
import org.labkey.api.query.QuerySchema;
import org.labkey.api.query.UserSchema;
import org.labkey.api.security.User;
import org.labkey.targetedms.TargetedMSSchema;
import org.labkey.targetedms.parser.list.ListDefinition;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public class SkylineListSchema extends UserSchema
{
    public static final String SCHEMA_NAME = "targetedmslists";

    public static final String ID_SEPARATOR = "_";
    public static final String UNION_PREFIX = "All" + ID_SEPARATOR;

    // Keyed by ContainerFilter.getCacheKey(), as ContainerFilter doesn't implement hashCode()
    private final Map<String, List<ListDefinition>> _listDefinitions = new HashMap<>();

    static public void register(Module module)
    {
        DefaultSchema.registerProvider(SCHEMA_NAME, new DefaultSchema.SchemaProvider(module)
        {
            @Override
            public QuerySchema createSchema(DefaultSchema schema, Module module)
            {
                return new SkylineListSchema(schema.getUser(), schema.getContainer());
            }
        });
    }

    public SkylineListSchema(User user, Container container)
    {
        super(SCHEMA_NAME, "Contains data from custom lists imported from Skyline documents", user, container, TargetedMSSchema.getSchema());
    }

    /** @return all lists in scope, cached for the lifetime of this schema. See {@link SkylineListManager#getListDefinitions} for ordering */
    @NotNull
    public List<ListDefinition> getListDefinitions(@Nullable ContainerFilter containerFilter)
    {
        ContainerFilter cf = containerFilter == null ? getDefaultContainerFilter() : containerFilter;
        return _listDefinitions.computeIfAbsent(cf.getCacheKey(), _ -> Collections.unmodifiableList(SkylineListManager.getListDefinitions(getContainer(), cf)));
    }

    @Override
    public @Nullable TableInfo createTable(String name, ContainerFilter cf)
    {
        if (name.toLowerCase().startsWith(UNION_PREFIX.toLowerCase()))
        {
            // Find all lists with the same name
            List<ListDefinition> listDefs = getListDefinitions(cf).stream().filter((l) -> name.equalsIgnoreCase(l.getUnionUserSchemaTableName())).collect(Collectors.toList());
            if (!listDefs.isEmpty())
            {
                // Use the first one as the base, as it is the most recently imported version
                ListDefinition firstListDef = listDefs.getFirst();
                SkylineListTable firstTable = new SkylineListTable(this, firstListDef);
                SkylineListUnionTable result = new SkylineListUnionTable(this, firstTable);

                // For all lists where the designs match exactly, union their contents into the base list
                for (int i = 1; i < listDefs.size(); i++)
                {
                    ListDefinition def = listDefs.get(i);
                    if (def.matches(firstListDef))
                    {
                        result.addUnionTable(new SkylineListTable(this, def));
                    }

                }
                return result;
            }
        }

        int separatorIndex = name.indexOf(ID_SEPARATOR);
        if (separatorIndex > 0)
        {
            try
            {
                long runId = Integer.parseInt(name.substring(0, separatorIndex));
                ListDefinition listDefinition = SkylineListManager.getListDefinition(cf == null ? getDefaultContainerFilter() : cf, getContainer(), runId, name);
                if (listDefinition != null)
                {
                    return new SkylineListTable(this, listDefinition);
                }
            }
            catch (NumberFormatException ignored) {}
        }
        return null;
    }

    @Override
    public Set<String> getTableNames()
    {
        List<ListDefinition> listDefs = getListDefinitions(null);
        Set<String> result = new HashSet<>();
        result.addAll(listDefs.stream().map(ListDefinition::getUserSchemaTableName).collect(Collectors.toSet()));
        result.addAll(listDefs.stream().map(ListDefinition::getUnionUserSchemaTableName).collect(Collectors.toSet()));
        return result;
    }
}
