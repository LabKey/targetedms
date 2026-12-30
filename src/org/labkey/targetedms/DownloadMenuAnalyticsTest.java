/*
 * Copyright (c) 2026 LabKey Corporation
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

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.data.Container;
import org.labkey.api.data.PropertyManager;
import org.labkey.api.data.PropertyManager.WritablePropertyMap;
import org.labkey.api.security.Group;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.ViewContext;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Clicks the download menu's items and checks the analytics events they send */
public class DownloadMenuAnalyticsTest extends AbstractContainerScopingTest
{
    // Private to AnalyticsServiceImpl in the core module, which this module can't reference
    private static final String ANALYTICS_CATEGORY = "analytics";

    private static final String FILE_NAME = "Study.sky.zip";

    private Map<String, String> _savedSettings;

    @Before
    public void enableAnalytics()
    {
        WritablePropertyMap settings = PropertyManager.getWritableProperties(ANALYTICS_CATEGORY, true);
        _savedSettings = new HashMap<>(settings);
        // Bypasses AnalyticsServiceImpl.setSettings(), so the registered CSP sources stay as they are
        settings.put("trackingStatus", "ga4FullUrl");
        settings.put("measurementId", "G-JUNIT");
        settings.save();
    }

    @After
    public void restoreAnalytics()
    {
        if (null != _savedSettings)
        {
            WritablePropertyMap settings = PropertyManager.getWritableProperties(ANALYTICS_CATEGORY, true);
            settings.clear();
            settings.putAll(_savedSettings);
            settings.save();
        }
    }

    @Test
    public void testDownloadEventPath() throws Exception
    {
        Container guestReadable = createContainer("Public");
        grantRole(SecurityManager.getGroup(Group.groupGuests), guestReadable, ReaderRole.class);
        Container restricted = createRestrictedContainer("Restricted");

        assertDownloadEvents("Guest-readable folder", guestReadable, guestReadable.getPath());
        assertDownloadEvents("Restricted folder", restricted, restricted.getId());
    }

    private void assertDownloadEvents(String message, Container c, String expectedPath)
    {
        TargetedMSRun run = new TargetedMSRun();
        run.setRunId(1);
        run.setContainer(c);
        run.setFileName(FILE_NAME);
        run.setDocumentSize(1L);

        List<NavTree> items;
        ActionURL url = new ActionURL(TargetedMSController.ShowPrecursorListAction.class, c);
        try (var _ = ViewContext.ensureViewContext(getAdmin(), c, url))
        {
            items = TargetedMSController.createDownloadMenu(run).getNavTree().getChildren();
        }

        List<String> scripts = items.stream()
            .map(NavTree::getScript)
            .filter(script -> null != script && script.contains("SkyDocDownload"))
            .toList();
        assertEquals(message + ": items that send an event", 2, scripts.size());

        for (String script : scripts)
        {
            JSONObject sent = click(script);
            JSONArray gtag = sent.getJSONArray("gtag");
            assertEquals(message + ": gtag event", "SkyDocDownload", gtag.getString(1));
            assertEquals(message + ": gtag path", expectedPath, gtag.getJSONObject(2).getString("path"));
            assertEquals(message + ": gtag fileName", FILE_NAME, gtag.getJSONObject(2).getString("fileName"));

            JSONArray gaq = sent.getJSONArray("gaq");
            assertEquals(message + ": _gaq event", "SkyDocDownload", gaq.getString(1));
            assertEquals(message + ": _gaq path", expectedPath, gaq.getString(2));
            assertEquals(message + ": _gaq file name", FILE_NAME, gaq.getString(3));
        }
    }

    /** Runs an onclick handler with both analytics libraries stubbed, and returns the arguments each one received */
    private static JSONObject click(String onClick)
    {
        String script = "var sent = {};\n" +
            "var _gaq = {push: function(args) { sent.gaq = args; }};\n" +
            "function gtag() { sent.gtag = Array.prototype.slice.call(arguments); }\n" +
            "function setTimeout() {}\n" +
            "(function() {" + onClick + "})();\n" +
            "JSON.stringify(sent);";

        // A private factory, because the global one is the sandbox for trigger scripts
        Context cx = new ContextFactory().enterContext();
        try
        {
            cx.setLanguageVersion(Context.VERSION_1_8);
            cx.setOptimizationLevel(-1);
            return new JSONObject(Context.toString(cx.evaluateString(cx.initStandardObjects(), script, "onclick", 1, null)));
        }
        finally
        {
            Context.exit();
        }
    }
}
