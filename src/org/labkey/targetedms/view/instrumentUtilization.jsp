<%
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
%>
<%@ page import="org.labkey.api.view.template.ClientDependencies" %>
<%@ page extends="org.labkey.api.jsp.JspBase" %>
<%!
    @Override
    public void addClientDependencies(ClientDependencies dependencies)
    {
        dependencies.add("internal/jQuery");
        dependencies.add("targetedms/yearCalendar");
    }
%>
<style nonce="<%=getScriptNonce()%>">
    /*
     * The LabKey page content column (.content-left) is a flexbox item. By default flex items have
     * min-width:auto, so they refuse to shrink below their widest child - a wide data region (e.g. the
     * Samples grid) therefore stretches the whole column and forces a page-level horizontal scrollbar.
     * Allowing the column to shrink to the viewport lets each grid scroll its own (wide) content instead of
     * widening the page.
     */
    .content-left {
        min-width: 0;
    }
    /*
     * Scroll only the data table, not the whole region: a scrolling element clips on every side, which would cut off
     * the button bar's menus and tooltips. The region's layout table has to be a block to be narrower than its content.
     */
    .content-left form[id^="lk-region-"] > table {
        display: block;
        width: fit-content;
        max-width: 100%;
    }
    .content-left form[id^="lk-region-"] > table > tbody,
    .content-left form[id^="lk-region-"] > table > tbody > tr,
    .content-left form[id^="lk-region-"] > table > tbody > tr > td {
        display: block;
    }
    .content-left form[id^="lk-region-"] .lk-region-section.center {
        max-width: 100%;
        overflow-x: auto;
    }
    /* Days with acquired samples drill into the Samples tab, so signal that they're clickable */
    #instrumentUtilizationCalendar .heatmap-shaded {
        cursor: pointer;
    }
</style>

<ul class="nav nav-tabs" id="utilizationTabs" role="tablist">
    <li class="active"><a href="#utilizationTabCalendar" data-utilization-tab="calendar">Calendar</a></li>
    <li><a href="#utilizationTabMonth" data-utilization-tab="month">Summary by Month</a></li>
    <li><a href="#utilizationTabDay" data-utilization-tab="day">Summary by Day</a></li>
    <li><a href="#utilizationTabSamples" data-utilization-tab="samples">All Replicates</a></li>
</ul>

<div class="sr-only" id="utilizationGridStatus" role="status"></div>

<div class="tab-content" style="padding-top: 15px;">
    <div class="tab-pane active" id="utilizationTabCalendar">
        <div style="text-align: center; width: 100%">
            <label for="utilizationMonthNumberSelect">Display:</label>
            <select id="utilizationMonthNumberSelect">
                <option value="1">1 month</option>
                <option value="4">4 months</option>
                <option value="12">12 months</option>
            </select>
        </div>

        <div id="instrumentUtilizationCalendarWrapper" style="min-height: 300px; max-width: 100%; overflow-x: auto;">
            <div id="instrumentUtilizationCalendar">
                Loading...
            </div>
        </div>

        <div class="heatmap-footer-container">
            <div class="heatmap-legend-container">
                <div class="heatmap-legend-label" style="text-align: right">No data</div>
                <div class="heatmap-legend">
                    <div class="heatmap-legend-element"></div>
                    <div class="heatmap-legend-element heatmap-shade0"></div>
                    <div class="heatmap-legend-element heatmap-shade3"></div>
                    <div class="heatmap-legend-element heatmap-shade6"></div>
                    <div class="heatmap-legend-element heatmap-shade9"></div>
                    <div class="heatmap-legend-element heatmap-shade13"></div>
                </div>
                <div class="heatmap-legend-label" id="heatmapFileLegendMax">Replicates acquired</div>
            </div>
        </div>
    </div>

    <div class="tab-pane" id="utilizationTabMonth">
        <div id="utilizationByMonthGrid"></div>
    </div>

    <div class="tab-pane" id="utilizationTabDay">
        <div id="utilizationByDayGrid"></div>
    </div>

    <div class="tab-pane" id="utilizationTabSamples">
        <div id="utilizationSamplesGrid"></div>
    </div>
</div>

<script type="text/javascript" nonce="<%=getScriptNonce()%>">
(function() {
    const instrumentName = LABKEY.ActionURL.getParameter('name');

    // Each tab queries across all folders, which is slow on large servers, so load it the first time it's shown.
    // Loading after its pane becomes visible also lets the calendar size itself.
    const loaders = {
        calendar: loadCalendar,
        month: function() {
            loadGrid('utilizationByMonthGrid', 'UtilizationByMonth', 'InstrumentUtilizationByMonth', '-MonthStart', 'MonthStart,RunCount,ReplicateCount');
        },
        day: function() {
            loadGrid('utilizationByDayGrid', 'UtilizationByDay', 'InstrumentUtilizationByDay', '-AcquisitionDate', 'AcquisitionDate,RunCount,ReplicateCount');
        },
        samples: function() {
            loadGrid('utilizationSamplesGrid', 'SampleFile', 'SampleFile', '-AcquiredTime');
        }
    };

    function loadGrid(renderTo, dataRegionName, queryName, sort, columns) {
        const container = document.getElementById(renderTo);
        const tabName = document.querySelector('#utilizationTabs li.active a').textContent;

        function setStatus(busy, message) {
            container.setAttribute('aria-busy', busy);
            document.getElementById('utilizationGridStatus').textContent = tabName + ' ' + message;
        }

        setStatus(true, 'loading');
        new LABKEY.QueryWebPart({
            renderTo: renderTo,
            dataRegionName: dataRegionName,
            schemaName: 'targetedms',
            queryName: queryName,
            columns: columns,
            sort: sort,
            filters: [ LABKEY.Filter.create('InstrumentNickname', instrumentName) ],
            containerFilter: LABKEY.Query.containerFilter.allFolders,
            frame: 'none',
            timeout: 5 * 60 * 1000, // The default is 30 seconds
            success: function() {
                setStatus(false, 'loaded');
            },
            failure: function(errorInfo) {
                // A failure callback replaces the default error rendering
                const error = document.createElement('div');
                error.className = 'labkey-error';
                error.textContent = errorInfo && errorInfo.exception ? errorInfo.exception : 'Failed loading data.';
                container.replaceChildren(error);
                setStatus(false, 'failed to load');
            }
        });
    }

    const tabLinks = document.querySelectorAll('#utilizationTabs a[data-utilization-tab]');
    const panes = {
        calendar: document.getElementById('utilizationTabCalendar'),
        month: document.getElementById('utilizationTabMonth'),
        day: document.getElementById('utilizationTabDay'),
        samples: document.getElementById('utilizationTabSamples')
    };

    function activate(which) {
        for (const link of tabLinks) {
            const li = link.parentNode;
            li.classList.toggle('active', link.getAttribute('data-utilization-tab') === which);
        }
        for (const key in panes) {
            if (panes[key]) {
                panes[key].classList.toggle('active', key === which);
            }
        }

        const loader = loaders[which];
        if (loader) {
            delete loaders[which];
            loader();
        }
    }

    for (const link of tabLinks) {
        link.addEventListener('click', function(e) {
            e.preventDefault();
            const which = link.getAttribute('data-utilization-tab');
            activate(which);
            rememberTab(which);
        });
    }

    function withTabParameter(url, which) {
        const [path, query = ''] = url.split('#')[0].split(/\?(.*)/s);
        const params = query.split('&').filter(param => param && !param.startsWith('utilizationTab='));
        return path + '?' + params.concat('utilizationTab=' + which).join('&');
    }

    /** Keeps the tab selected when the page is reloaded, including by sorting, filtering, or paging another grid */
    function rememberTab(which) {
        window.history.replaceState(window.history.state, '', withTabParameter(window.location.href, which));
        // Grids that aren't loaded by AJAX navigate to a URL based on the one they were rendered with, not the current one
        for (const region of Object.values(LABKEY.DataRegions)) {
            if (!region.async && region.requestURL) {
                region.requestURL = withTabParameter(region.requestURL, which);
            }
        }
    }

    let calendar = null;
    let maxFileCount = 0;
    let newestDataDate = new Date();

    let dateOnly = function (d) {
        let dateTime = new Date(d);
        return new Date(dateTime.getFullYear(), dateTime.getMonth(), dateTime.getDate());
    };

    let formatDate = function (d) {
        let pad = function (n) { return (n < 10 ? '0' : '') + n; };
        return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate());
    };

    function addEvent(data, date) {
        data.push({
            startDate: new Date(date.getTime()),
            endDate: new Date(date.getTime()),
            fileCount: 0,
            runCount: 0,
            id: data.length
        });
    }

    function loadData(callback) {
        LABKEY.Query.selectRows({
            schemaName: 'targetedms',
            queryName: 'InstrumentUtilizationByDay',
            containerFilter: LABKEY.Query.containerFilter.allFolders,
            columns: 'AcquisitionDate,ReplicateCount,RunCount',
            sort: 'AcquisitionDate',
            filterArray: [ LABKEY.Filter.create('InstrumentNickname', instrumentName) ],
            success: function (response) {
                const rows = response.rows || [];

                let data = [];
                if (!rows.length) {
                    callback(data);
                    return;
                }

                let firstDate = dateOnly(rows[0].AcquisitionDate);
                let lastDate = dateOnly(rows[rows.length - 1].AcquisitionDate);

                // Fill in every day in the range so the heatmap renders contiguous months
                let cursor = new Date(firstDate.getTime());
                while (cursor.getTime() <= lastDate.getTime()) {
                    addEvent(data, cursor);
                    cursor.setDate(cursor.getDate() + 1);
                }

                let currentIndex = 0;
                for (let i = 0; i < rows.length; i++) {
                    let d = dateOnly(rows[i].AcquisitionDate);
                    while (data[currentIndex] && data[currentIndex].startDate.getTime() !== d.getTime()) {
                        currentIndex++;
                    }
                    if (!data[currentIndex]) {
                        continue;
                    }
                    data[currentIndex].fileCount = rows[i].ReplicateCount || 0;
                    data[currentIndex].runCount = rows[i].RunCount || 0;
                    maxFileCount = Math.max(maxFileCount, data[currentIndex].fileCount);
                }

                callback(data);
            },
            failure: function (errorInfo) {
                $('#instrumentUtilizationCalendar').text('Failed loading data. ' + (errorInfo && errorInfo.exception ? errorInfo.exception : ''));
            }
        });
    }

    function updateMonths() {
        let monthCount = parseInt($('#utilizationMonthNumberSelect').val());
        $('#instrumentUtilizationCalendarWrapper').attr('class', 'months-' + monthCount);

        if (calendar) {
            let originalMonthCount = calendar.getNumberMonthsDisplayed();
            let startDate = null;

            if (originalMonthCount < monthCount) {
                startDate = new Date(calendar.getStartDate());
                let endDate = new Date(calendar.getStartDate());
                endDate.setMonth(endDate.getMonth() + monthCount - 1);
                while (endDate.getTime() > newestDataDate.getTime()) {
                    endDate.setMonth(endDate.getMonth() - 1);
                    startDate.setMonth(startDate.getMonth() - 1);
                }
            }
            else {
                let endDate = new Date(calendar.getStartDate());
                endDate.setMonth(endDate.getMonth() + originalMonthCount - monthCount);
                startDate = endDate;
            }

            calendar.setNumberMonthsDisplayed(monthCount);
            if (startDate) {
                calendar.setStartDate(startDate);
            }
        }
    }

    function loadCalendar() {
        loadData(function (data) {
            if (!data.length) {
                $('#instrumentUtilizationCalendar').text('No replicates acquired by this instrument.');
                return;
            }

            newestDataDate = new Date(data[data.length - 1].startDate);
            let monthsToShow = 4;

            let startDate = new Date(newestDataDate);
            startDate.setMonth(startDate.getMonth() - monthsToShow + 1);

            $('#utilizationMonthNumberSelect').val(monthsToShow);
            updateMonths();
            $('#utilizationMonthNumberSelect').on('change', updateMonths);

            $('#heatmapFileLegendMax').text(maxFileCount + ' replicate' + (maxFileCount === 1 ? '' : 's'));

            calendar = new Calendar('#instrumentUtilizationCalendar', {
                startDate: startDate,
                style: 'custom',
                numberMonthsDisplayed: monthsToShow,
                enableRangeSelection: false,
                mouseOnDay: function (e) {
                    let event = e.events.length > 0 ? e.events[0] : null;

                    let content = '<div class="event-tooltip-content">';
                    if (!event || event.fileCount === 0) {
                        content += '<div>No replicates</div>';
                    }
                    else {
                        content += '<div>' + event.fileCount + ' replicate' + (event.fileCount === 1 ? '' : 's') + ' acquired</div>';
                        content += '<div>' + event.runCount + ' Skyline document' + (event.runCount === 1 ? '' : 's') + '</div>';
                    }
                    content += '</div>';

                    $(e.element).popover({
                        trigger: 'manual',
                        container: 'body',
                        html: true,
                        content: content
                    });
                    $(e.element).popover('show');
                },
                mouseOutDay: function (e) {
                    $(e.element).popover('hide');
                },
                clickDay: function (e) {
                    // Drill into the samples acquired on the clicked day, matching the summary-grid links:
                    // navigate to this page on the Samples tab with a single-day AcquiredTime filter applied.
                    let event = e.events && e.events.length > 0 ? e.events[0] : null;
                    if (!event || !event.fileCount) {
                        return;
                    }
                    window.location = LABKEY.ActionURL.buildURL('targetedms', 'showInstrument', null, {
                        name: instrumentName,
                        utilizationTab: 'samples',
                        'SampleFile.AcquiredTime~dateeq': formatDate(dateOnly(e.date))
                    });
                },
                dataSource: data
            });

            calendar.setCustomDayRenderer(function (element, date) {
                let events = calendar.getEvents(date);
                if (events && events.length) {
                    let e = events[0];
                    if (e.fileCount > 0) {
                        let divisor = Math.max(maxFileCount, 1);
                        element.classList.add('heatmap-shaded');
                        element.classList.add('heatmap-shade' + (Math.round((e.fileCount / divisor) * 13.0)));
                    }
                }
            });
        });
    }

    function getInitialTab() {
        // Set by rememberTab(), and by summary-grid count cells and calendar days, which link to the samples tab
        const requested = LABKEY.ActionURL.getParameter('utilizationTab');
        return Object.hasOwn(panes, requested) ? requested : 'calendar';
    }

    // Column header menus open inside the scrolling part of the grid, so keep them within its right edge and make room below
    $(document).on('shown.bs.dropdown hidden.bs.dropdown', '.content-left form[id^="lk-region-"] .lk-region-section.center', function(e) {
        this.style.paddingBottom = '';
        const menu = $(e.target).find('.dropdown-menu:visible');
        if (e.type === 'shown' && menu.length) {
            const bounds = this.getBoundingClientRect();
            menu.toggleClass('dropdown-menu-right', menu[0].getBoundingClientRect().right > bounds.right);
            const hidden = menu[0].getBoundingClientRect().bottom - bounds.bottom;
            if (hidden > 0) {
                this.style.paddingBottom = Math.ceil(hidden) + 20 + 'px'; // Extra for the menu's shadow and a scrollbar
            }
        }
        else {
            $(e.target).find('.dropdown-menu').removeClass('dropdown-menu-right');
        }
    });

    activate(getInitialTab());
})();
</script>
