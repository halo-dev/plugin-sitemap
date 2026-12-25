import { definePlugin } from '@halo-dev/ui-shared'
import type { PluginTab } from '@halo-dev/ui-shared'
import { markRaw } from 'vue'

import SitemapTab from './views/SitemapTab.vue'

export default definePlugin({
    components: {},
    routes: [],
    extensionPoints: {
        'plugin:self:tabs:create': (): PluginTab[] => [
            {
                id: 'sitemap-console',
                label: '概览',
                component: markRaw(SitemapTab),
                permissions: [],
            },
        ],
    },
})
