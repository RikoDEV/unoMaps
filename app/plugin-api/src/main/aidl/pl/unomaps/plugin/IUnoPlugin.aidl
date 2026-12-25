// SPDX-License-Identifier: Apache-2.0
package pl.unomaps.plugin;

import pl.unomaps.plugin.IUnoPluginResult;

/**
 * What unoMaps asks of a plugin. All of it is oneway, so that a plugin that hangs holds nothing up. Methods are only
 * ever added at the end.
 */
oneway interface IUnoPlugin {
    void describe(IUnoPluginResult result);
    void area(String request, IUnoPluginResult result);
    void report(String report, IUnoPluginResult result);
    void vote(String vote, IUnoPluginResult result);
}
