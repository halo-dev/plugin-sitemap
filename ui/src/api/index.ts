import { axiosInstance } from '@halo-dev/api-client'

import { SitemapConsoleV1alpha1Api } from './generated'

export const sitemapConsoleApi = new SitemapConsoleV1alpha1Api(undefined, '', axiosInstance)
