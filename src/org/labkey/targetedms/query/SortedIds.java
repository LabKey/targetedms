/*
 * Copyright (c) 2026 LabKey Corporation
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

package org.labkey.targetedms.query;

import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlSelector;
import org.labkey.targetedms.TargetedMSManager;

import java.util.Arrays;
import java.util.stream.LongStream;

// Caches reject raw arrays as mutable, so expose only lookups
record SortedIds(long[] ids)
{
    static SortedIds select(SQLFragment sql)
    {
        LongStream.Builder ids = LongStream.builder();
        new SqlSelector(TargetedMSManager.getSchema(), sql).forEach(Long.class, ids::add);
        return new SortedIds(ids.build().sorted().toArray());
    }

    boolean contains(long id)
    {
        return Arrays.binarySearch(ids, id) >= 0;
    }
}
