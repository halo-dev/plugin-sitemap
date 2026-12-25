package run.halo.sitemap;

import org.springframework.stereotype.Component;
import run.halo.app.plugin.BasePlugin;
import run.halo.app.plugin.PluginContext;

/**
 * @author ryanwang
 * @since 2.0.0
 */
@Component
public class SitemapPlugin extends BasePlugin {

    private final SitemapSnapshotStore snapshotStore;

    public SitemapPlugin(PluginContext pluginContext, SitemapSnapshotStore snapshotStore) {
        super(pluginContext);
        this.snapshotStore = snapshotStore;
    }

    @Override
    public void start() {}

    @Override
    public void stop() {}

    @Override
    public void delete() {
        snapshotStore.deleteAll();
    }
}
