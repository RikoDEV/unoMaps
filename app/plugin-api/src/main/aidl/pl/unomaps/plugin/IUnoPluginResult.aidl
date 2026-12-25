// SPDX-License-Identifier: Apache-2.0
package pl.unomaps.plugin;

/** Where a plugin puts its answer. */
oneway interface IUnoPluginResult {
    void done(String json);
}
