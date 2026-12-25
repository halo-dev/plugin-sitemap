<script lang="ts" setup>
import type { Plugin } from '@halo-dev/api-client'
import { consoleApiClient } from '@halo-dev/api-client'
import {
    createTableColumnHelper,
    Dialog,
    IconDeleteBin,
    IconExternalLinkLine,
    IconEye,
    IconRefreshLine,
    Toast,
    VAlert,
    VButton,
    VCard,
    VEmpty,
    VLoading,
    VModal,
    VTable,
    VTag,
} from '@halo-dev/components'
import { isAxiosError } from 'axios'
import { computed, inject, onBeforeUnmount, onMounted, ref } from 'vue'
import type { Ref } from 'vue'

import { sitemapConsoleApi } from '@/api'
import type {
    SitemapFileContent,
    SitemapFileInfo,
    SitemapStatus,
    SitemapUrlEntry,
} from '@/api/generated'

type JsonObject = Record<string, unknown>

interface SitemapUrlRow extends SitemapUrlEntry {
    rowKey: string
    rowNumber: number
}

const FILE_PAGE_SIZE = 50
const POLL_INTERVAL_MS = 1500
const MIN_INTERVAL_HOURS = 1
const MAX_INTERVAL_HOURS = 168

const SOURCE_LABELS: Record<string, string> = {
    index: '索引',
    posts: '文章',
    pages: '单页面',
    categories: '分类',
    tags: '标签',
    'list-pages': '列表页',
}

const SOURCE_ORDER = ['posts', 'pages', 'categories', 'tags', 'list-pages']

const plugin = inject<Ref<Plugin | undefined>>('plugin')
const pluginName = computed(() => plugin?.value?.metadata?.name || 'PluginSitemap')

const status = ref<SitemapStatus>()
const statusLoading = ref(true)
const statusError = ref('')
const rebuilding = ref(false)
const clearingCache = ref(false)

const configLoading = ref(true)
const configSaving = ref(false)
const configLoadError = ref('')
const configSaveError = ref('')
const config = ref<JsonObject>({})
const hasStoredInterval = ref(false)
const savedInterval = ref<number | null>(null)
const intervalInput = ref<number | string>(6)
const intervalTouched = ref(false)

const fileModalVisible = ref(false)
const activeFile = ref<SitemapFileInfo>()
const fileContent = ref<SitemapFileContent>()
const fileContentLoading = ref(false)
const fileMoreLoading = ref(false)
const fileContentError = ref('')
const fileNotFound = ref(false)

let statusRequestId = 0
let pollTimer: ReturnType<typeof setTimeout> | undefined
let fileRequestSession = 0

const cacheFiles = computed(() => {
    return [...(status.value?.files ?? [])].sort(compareFiles)
})

const isEmptySnapshot = computed(
    () => Boolean(status.value?.cached) && cacheFiles.value.length === 0,
)

const statusTone = computed(() => {
    if (status.value?.refreshing) {
        return 'warning'
    }
    if (!status.value?.cached) {
        return 'neutral'
    }
    if (status.value?.expired) {
        return 'warning'
    }
    return 'success'
})

const statusLabel = computed(() => {
    if (!status.value) {
        return ''
    }
    if (status.value.refreshing) {
        return '正在重建'
    }
    if (!status.value.cached) {
        return '尚未缓存'
    }
    if (status.value.expired) {
        return '缓存已过期'
    }
    return isEmptySnapshot.value ? '已缓存' : '缓存有效'
})

const statusDescription = computed(() => {
    const current = status.value
    if (!current) {
        return ''
    }
    if (current.refreshing) {
        return current.cached
            ? '正在后台生成新的站点地图，完成后会自动更新。'
            : '正在首次生成站点地图，完成后会自动更新。'
    }
    if (!current.cached) {
        return '尚无缓存快照，首次访问站点地图或手动重建后会生成。'
    }
    if (current.expired) {
        return '缓存已超过刷新间隔，下次访问站点地图时会先在后台重建。'
    }
    if (isEmptySnapshot.value) {
        return '当前没有公开内容，因此没有生成站点地图文件。'
    }
    return '站点地图缓存正常，可直接访问。'
})

const filesEmptyTitle = computed(() => {
    if (!status.value?.cached) {
        return status.value?.refreshing ? '正在生成站点地图' : '尚未生成站点地图'
    }
    return '当前没有公开内容'
})

const filesEmptyMessage = computed(() => {
    if (!status.value?.cached) {
        return status.value?.refreshing
            ? '生成完成后会在此显示缓存文件。'
            : '首次访问站点地图或手动生成后会显示缓存文件。'
    }
    return '没有可生成的站点地图文件，发布内容后可重新生成。'
})

const parsedInterval = computed(() => parseInterval(intervalInput.value))

const intervalError = computed(() => {
    const value = parsedInterval.value
    if (value === null || value < MIN_INTERVAL_HOURS || value > MAX_INTERVAL_HOURS) {
        return '请输入 1–168 之间的整数'
    }
    return ''
})

const showIntervalError = computed(() => intervalTouched.value && Boolean(intervalError.value))

const canSaveInterval = computed(() => {
    return (
        !configLoading.value &&
        !configSaving.value &&
        !configLoadError.value &&
        !intervalError.value &&
        parsedInterval.value !== null &&
        parsedInterval.value !== savedInterval.value
    )
})

const displayFile = computed(() => fileContent.value?.file ?? activeFile.value)

const modalRows = computed<SitemapUrlRow[]>(() =>
    (fileContent.value?.entries ?? []).map((entry, index) => ({
        ...entry,
        rowKey: `${index}-${entry.loc ?? ''}`,
        rowNumber: index + 1,
    })),
)

const modalTotalEntries = computed(() => fileContent.value?.totalEntries ?? 0)

const modalHasMore = computed(() => fileContent.value?.hasMore === true)

const fileFooterSummary = computed(() => {
    if (fileContent.value) {
        return `已加载 ${formatNumber(modalRows.value.length)} / ${formatNumber(modalTotalEntries.value)} 条`
    }
    if (fileNotFound.value) {
        return '文件已不存在'
    }
    if (fileContentError.value) {
        return '读取失败'
    }
    return '正在读取文件内容'
})

function compareFiles(left: SitemapFileInfo, right: SitemapFileInfo) {
    if (Boolean(left.index) !== Boolean(right.index)) {
        return left.index ? -1 : 1
    }
    const leftOrder = SOURCE_ORDER.indexOf(left.source ?? '')
    const rightOrder = SOURCE_ORDER.indexOf(right.source ?? '')
    if (leftOrder !== rightOrder) {
        if (leftOrder === -1) {
            return 1
        }
        if (rightOrder === -1) {
            return -1
        }
        return leftOrder - rightOrder
    }
    if (leftOrder === -1 && left.source !== right.source) {
        return (left.source ?? '').localeCompare(right.source ?? '')
    }
    return (left.filename ?? '').localeCompare(right.filename ?? '', undefined, {
        numeric: true,
    })
}

function sourceLabel(source?: string) {
    if (!source) {
        return '未知来源'
    }
    return SOURCE_LABELS[source] ?? source
}

function formatNumber(value?: number) {
    return new Intl.NumberFormat('zh-CN').format(value ?? 0)
}

function formatBytes(bytes?: number) {
    const value = bytes ?? 0
    if (value < 1024) {
        return `${value} B`
    }
    const units = ['KB', 'MB', 'GB']
    let size = value
    let unitIndex = -1
    do {
        size /= 1024
        unitIndex += 1
    } while (size >= 1024 && unitIndex < units.length - 1)
    return `${new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 1 }).format(size)} ${units[unitIndex] ?? 'GB'}`
}

function formatDateTime(value?: string | null) {
    if (!value) {
        return '—'
    }
    const date = new Date(value)
    if (Number.isNaN(date.getTime())) {
        return value
    }
    const pad = (part: number) => String(part).padStart(2, '0')
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

function formatLastModified(value?: string) {
    if (!value) {
        return '—'
    }
    if (/^\d{4}-\d{2}-\d{2}$/.test(value)) {
        return value
    }
    return formatDateTime(value)
}

const fileTableColumn = createTableColumnHelper<SitemapFileInfo>()
const fileTableColumns = fileTableColumn.columns([
    fileTableColumn.accessor('filename', {
        header: '文件',
        meta: { minWidth: 160 },
    }),
    fileTableColumn.accessor('source', {
        header: '来源',
        cell: ({ getValue }) => sourceLabel(getValue()),
        meta: { width: 88 },
    }),
    fileTableColumn.display({
        id: 'kind',
        header: '类型',
        meta: { width: 128 },
    }),
    fileTableColumn.accessor('sizeBytes', {
        header: '大小',
        cell: ({ getValue }) => formatBytes(getValue()),
        meta: { width: 96 },
    }),
    fileTableColumn.display({
        id: 'address',
        header: '访问地址',
        meta: { minWidth: 220 },
    }),
    fileTableColumn.display({
        id: 'actions',
        header: '操作',
        meta: { align: 'right', width: 116 },
    }),
])

const urlTableColumn = createTableColumnHelper<SitemapUrlRow>()
const urlTableColumns = urlTableColumn.columns([
    urlTableColumn.accessor('rowNumber', {
        header: '#',
        meta: { align: 'right', width: 56, tdClass: 'index-cell' },
    }),
    urlTableColumn.display({
        id: 'loc',
        header: 'URL',
        meta: { minWidth: 360, tdClass: 'entry-url-cell' },
    }),
    urlTableColumn.display({
        id: 'modified',
        header: '最后修改',
        meta: { width: 180, tdClass: 'modified-cell' },
    }),
])

function fileRowKey(file: SitemapFileInfo) {
    return file.filename ?? file.path ?? ''
}

function isHttpUrl(value?: string) {
    if (!value) {
        return false
    }
    try {
        const url = new URL(value)
        return url.protocol === 'http:' || url.protocol === 'https:'
    } catch {
        return false
    }
}

function asJsonObject(value: unknown): JsonObject {
    if (value && typeof value === 'object' && !Array.isArray(value)) {
        return { ...(value as JsonObject) }
    }
    return {}
}

function parseInterval(value: unknown): number | null {
    if (value === '' || value === null || value === undefined) {
        return null
    }
    const parsed =
        typeof value === 'number'
            ? value
            : typeof value === 'string' && value.trim()
              ? Number(value)
              : Number.NaN
    if (!Number.isInteger(parsed) || parsed < MIN_INTERVAL_HOURS || parsed > MAX_INTERVAL_HOURS) {
        return null
    }
    return parsed
}

function getErrorStatus(error: unknown) {
    return isAxiosError(error) ? error.response?.status : undefined
}

function getErrorMessage(error: unknown, fallback: string) {
    if (isAxiosError(error)) {
        const data = error.response?.data
        if (
            data &&
            typeof data === 'object' &&
            'message' in data &&
            typeof data.message === 'string' &&
            data.message.trim()
        ) {
            return data.message
        }
        if (!error.response) {
            return '无法连接到 Halo 服务，请检查网络后重试'
        }
        if (error.response.status === 403) {
            return '当前账号没有执行该操作的权限'
        }
        if (error.response.status === 404) {
            return '请求的内容不存在或已被移除'
        }
        if (error.response.status === 409) {
            return '站点地图正在重建，请稍后再试'
        }
    }
    if (error instanceof Error && error.message && !error.message.startsWith('Request failed')) {
        return error.message
    }
    return fallback
}

function clearPollTimer() {
    if (pollTimer !== undefined) {
        clearTimeout(pollTimer)
        pollTimer = undefined
    }
}

function schedulePoll() {
    clearPollTimer()
    pollTimer = setTimeout(() => {
        pollTimer = undefined
        void loadStatus({ silent: true })
    }, POLL_INTERVAL_MS)
}

function syncIntervalFromStatus() {
    if (
        status.value &&
        !hasStoredInterval.value &&
        !intervalTouched.value &&
        typeof status.value.refreshIntervalHours === 'number'
    ) {
        const hours = parseInterval(status.value.refreshIntervalHours)
        if (hours !== null) {
            intervalInput.value = hours
            savedInterval.value = hours
        }
    }
}

async function loadStatus(options: { silent?: boolean } = {}) {
    const requestId = ++statusRequestId
    if (!options.silent) {
        statusLoading.value = true
        statusError.value = ''
    }
    try {
        const { data } = await sitemapConsoleApi.getSitemapStatus()
        if (requestId !== statusRequestId) {
            return
        }
        status.value = data
        statusError.value = ''
        syncIntervalFromStatus()
        if (data.refreshing) {
            schedulePoll()
        } else {
            clearPollTimer()
        }
    } catch (error) {
        if (requestId !== statusRequestId) {
            return
        }
        clearPollTimer()
        statusError.value = getErrorMessage(error, '获取站点地图状态失败')
    } finally {
        if (!options.silent && requestId === statusRequestId) {
            statusLoading.value = false
        }
    }
}

async function loadConfig() {
    configLoading.value = true
    configLoadError.value = ''
    try {
        const { data } = await consoleApiClient.plugin.plugin.fetchPluginJsonConfig({
            name: pluginName.value,
        })
        config.value = asJsonObject(data)
        const sitemapConfig = asJsonObject(config.value.sitemap)
        const storedInterval = parseInterval(sitemapConfig.refreshIntervalHours)
        if (storedInterval !== null) {
            hasStoredInterval.value = true
            intervalInput.value = storedInterval
            savedInterval.value = storedInterval
        } else {
            hasStoredInterval.value = false
            syncIntervalFromStatus()
        }
        intervalTouched.value = false
        configSaveError.value = ''
    } catch (error) {
        configLoadError.value = getErrorMessage(error, '读取插件配置失败')
    } finally {
        configLoading.value = false
    }
}

async function triggerRebuild() {
    if (rebuilding.value || status.value?.refreshing) {
        return
    }
    rebuilding.value = true
    statusError.value = ''
    try {
        const { data } = await sitemapConsoleApi.refreshSitemap()
        status.value = data
        if (data.refreshing) {
            schedulePoll()
        } else {
            clearPollTimer()
        }
        Toast.success('已开始重建站点地图')
    } catch (error) {
        const message = getErrorMessage(error, '触发站点地图重建失败')
        statusError.value = message
        Toast.error(message)
    } finally {
        rebuilding.value = false
    }
}

function requestClearCache() {
    if (
        !status.value?.cached ||
        status.value.refreshing ||
        clearingCache.value ||
        rebuilding.value
    ) {
        return
    }
    Dialog.warning({
        title: '清理站点地图缓存',
        description: '将删除当前站点已生成的站点地图缓存，下次访问时会重新生成。',
        confirmType: 'danger',
        confirmText: '清理',
        cancelText: '取消',
        onConfirm: async () => {
            clearingCache.value = true
            try {
                const { data } = await sitemapConsoleApi.clearSitemapCache()
                status.value = data
                statusError.value = ''
                clearPollTimer()
                Toast.success('站点地图缓存已清理')
            } catch (error) {
                const message = getErrorMessage(error, '清理站点地图缓存失败')
                Toast.error(message)
                if (getErrorStatus(error) === 409) {
                    await loadStatus({ silent: true })
                }
            } finally {
                clearingCache.value = false
            }
        },
    })
}

function handleIntervalInput() {
    intervalTouched.value = true
    configSaveError.value = ''
}

async function saveInterval() {
    intervalTouched.value = true
    configSaveError.value = ''
    if (!canSaveInterval.value || parsedInterval.value === null) {
        return
    }
    const value = parsedInterval.value
    configSaving.value = true
    try {
        const nextConfig: JsonObject = {
            ...config.value,
            sitemap: {
                ...asJsonObject(config.value.sitemap),
                refreshIntervalHours: value,
            },
        }
        await consoleApiClient.plugin.plugin.updatePluginJsonConfig({
            name: pluginName.value,
            body: nextConfig,
        })
        config.value = nextConfig
        hasStoredInterval.value = true
        savedInterval.value = value
        intervalInput.value = value
        intervalTouched.value = false
        Toast.success('自动刷新间隔已保存')
        await loadStatus({ silent: true })
    } catch (error) {
        configSaveError.value = getErrorMessage(error, '保存自动刷新间隔失败')
        Toast.error(configSaveError.value)
    } finally {
        configSaving.value = false
    }
}

function openFile(file: SitemapFileInfo) {
    if (!file.filename) {
        return
    }
    fileRequestSession += 1
    activeFile.value = file
    fileContent.value = undefined
    fileContentError.value = ''
    fileNotFound.value = false
    fileModalVisible.value = true
    void loadFilePage(0, false)
}

function closeFileModal() {
    fileRequestSession += 1
    fileModalVisible.value = false
    fileContent.value = undefined
    fileContentError.value = ''
    fileNotFound.value = false
    fileContentLoading.value = false
    fileMoreLoading.value = false
}

function reloadFile() {
    void loadFilePage(0, false)
}

function loadMore() {
    if (fileMoreLoading.value || !fileContent.value || !modalHasMore.value) {
        return
    }
    void loadFilePage(modalRows.value.length, true)
}

async function loadFilePage(offset: number, append: boolean) {
    const filename = activeFile.value?.filename
    if (!filename) {
        fileContentError.value = '缺少文件名'
        return
    }
    const session = fileRequestSession
    if (append) {
        fileMoreLoading.value = true
    } else {
        fileContentLoading.value = true
        fileContent.value = undefined
        fileContentError.value = ''
        fileNotFound.value = false
    }
    try {
        const { data } = await sitemapConsoleApi.getSitemapFile({
            filename,
            offset,
            limit: FILE_PAGE_SIZE,
        })
        if (session !== fileRequestSession) {
            return
        }
        if (append && fileContent.value) {
            fileContent.value = {
                ...data,
                entries: [...(fileContent.value.entries ?? []), ...(data.entries ?? [])],
            }
        } else {
            fileContent.value = data
        }
        if (data.file) {
            activeFile.value = data.file
        }
        fileContentError.value = ''
    } catch (error) {
        if (session !== fileRequestSession) {
            return
        }
        if (!append && getErrorStatus(error) === 404) {
            fileNotFound.value = true
            fileContentError.value = ''
        } else {
            fileContentError.value = getErrorMessage(
                error,
                append ? '加载更多文件内容失败' : '读取文件内容失败',
            )
        }
    } finally {
        if (session === fileRequestSession) {
            if (append) {
                fileMoreLoading.value = false
            } else {
                fileContentLoading.value = false
            }
        }
    }
}

onMounted(() => {
    void loadStatus()
    void loadConfig()
})

onBeforeUnmount(() => {
    clearPollTimer()
    fileRequestSession += 1
})
</script>

<template>
    <div class="sitemap-console">
        <VCard title="缓存状态" class="w-full max-w-5xl">
            <template #actions>
                <VButton
                    size="sm"
                    :loading="statusLoading"
                    :disabled="statusLoading"
                    @click="loadStatus()"
                >
                    <template #icon>
                        <IconRefreshLine />
                    </template>
                    刷新状态
                </VButton>
            </template>

            <div v-if="!status && statusLoading" class="panel-loading">
                <VLoading />
            </div>

            <VAlert
                v-else-if="!status"
                color="danger"
                title="无法获取站点地图状态"
                :description="statusError || '请稍后重试'"
                :closable="false"
            >
                <template #actions>
                    <VButton size="sm" @click="loadStatus()">重试</VButton>
                </template>
            </VAlert>

            <div v-else class="status-body">
                <div class="status-overview">
                    <div class="status-info">
                        <div class="status-topline">
                            <span
                                class="status-pill"
                                :class="`status-pill--${statusTone}`"
                                role="status"
                                aria-live="polite"
                            >
                                <span
                                    class="status-dot"
                                    :class="{ 'status-dot--pulsing': status.refreshing }"
                                    aria-hidden="true"
                                ></span>
                                {{ statusLabel }}
                            </span>
                            <a
                                v-if="status.sitemapUrl"
                                class="external-link status-url"
                                :href="status.sitemapUrl"
                                target="_blank"
                                rel="noopener noreferrer"
                            >
                                <span class="status-url-text">{{ status.sitemapUrl }}</span>
                                <IconExternalLinkLine />
                            </a>
                        </div>
                        <p class="status-description">{{ statusDescription }}</p>
                    </div>

                    <div class="status-actions">
                        <VButton
                            color="primary"
                            size="sm"
                            :loading="rebuilding"
                            :disabled="rebuilding || status.refreshing"
                            @click="triggerRebuild"
                        >
                            <template #icon>
                                <IconRefreshLine />
                            </template>
                            重建站点地图
                        </VButton>
                        <VButton
                            size="sm"
                            :loading="clearingCache"
                            :disabled="
                                !status.cached || status.refreshing || clearingCache || rebuilding
                            "
                            @click="requestClearCache"
                        >
                            <template #icon>
                                <IconDeleteBin />
                            </template>
                            清理缓存
                        </VButton>
                    </div>
                </div>

                <div class="status-metrics">
                    <div class="metric">
                        <span class="metric-label">收录 URL</span>
                        <span class="metric-value">
                            {{ status.cached ? formatNumber(status.urlCount) : '—' }}
                        </span>
                    </div>
                    <div class="metric">
                        <span class="metric-label">子站点地图</span>
                        <span class="metric-value">
                            {{ status.cached ? formatNumber(status.pageCount) : '—' }}
                            <span v-if="status.cached" class="metric-unit">个</span>
                        </span>
                    </div>
                    <div class="metric">
                        <span class="metric-label">缓存大小</span>
                        <span class="metric-value metric-value--small">
                            {{ status.cached ? formatBytes(status.totalSizeBytes) : '—' }}
                        </span>
                    </div>
                    <div class="metric">
                        <span class="metric-label">刷新间隔</span>
                        <span class="metric-value">
                            {{ status.refreshIntervalHours ?? 6 }}
                            <span class="metric-unit">小时</span>
                        </span>
                    </div>
                </div>

                <div v-if="status.cached" class="status-times">
                    <span class="time-item">
                        <span class="time-label">生成时间</span>
                        <time
                            class="time-value"
                            :datetime="status.generatedAt"
                            :title="status.generatedAt"
                        >
                            {{ formatDateTime(status.generatedAt) }}
                        </time>
                    </span>
                    <span class="time-item">
                        <span class="time-label">预计过期</span>
                        <time
                            class="time-value"
                            :class="{ 'time-value--expired': status.expired }"
                            :datetime="status.expiresAt"
                            :title="status.expiresAt"
                        >
                            {{ formatDateTime(status.expiresAt) }}
                        </time>
                        <span v-if="status.expired" class="expired-hint">已过期</span>
                    </span>
                </div>

                <VAlert
                    v-if="status.lastFailure"
                    class="status-alert"
                    color="danger"
                    title="最近一次重建失败"
                    :closable="false"
                >
                    <template #description>
                        <time
                            v-if="status.lastFailure.occurredAt"
                            class="failure-time"
                            :datetime="status.lastFailure.occurredAt"
                        >
                            {{ formatDateTime(status.lastFailure.occurredAt) }}
                        </time>
                        <p class="failure-message">
                            {{ status.lastFailure.message || '未返回错误信息' }}
                        </p>
                    </template>
                </VAlert>

                <VAlert
                    v-if="statusError"
                    class="status-alert"
                    color="warning"
                    title="状态刷新失败"
                    :description="statusError"
                    :closable="false"
                >
                    <template #actions>
                        <VButton size="sm" @click="loadStatus()">重试</VButton>
                    </template>
                </VAlert>
            </div>
        </VCard>

        <VCard
            v-if="status"
            title="生成文件"
            class="files-card w-full max-w-5xl"
            flush
        >
            <template #actions>
                <span class="card-header-meta">
                    {{
                        status.cached
                            ? `${cacheFiles.length} 个文件 · ${formatBytes(status.totalSizeBytes)}`
                            : '暂无缓存文件'
                    }}
                </span>
            </template>

            <VEmpty
                v-if="cacheFiles.length === 0"
                class="files-empty"
                :title="filesEmptyTitle"
                :message="filesEmptyMessage"
            >
                <template v-if="!status.refreshing" #actions>
                    <VButton
                        :color="status.cached ? 'neutral' : 'primary'"
                        size="sm"
                        :loading="rebuilding"
                        @click="triggerRebuild"
                    >
                        {{ status.cached ? '重新生成' : '立即生成' }}
                    </VButton>
                </template>
            </VEmpty>

            <VTable
                v-else
                :columns="fileTableColumns"
                :data="cacheFiles"
                :row-key="fileRowKey"
            >
                <template #cell-filename="{ original }">
                    <code class="file-name">{{ original.filename }}</code>
                </template>
                <template #cell-kind="{ original }">
                    <VTag :color="original.index ? 'primary' : 'neutral'" rounded>
                        {{ original.index ? '站点地图索引' : '子站点地图' }}
                    </VTag>
                </template>
                <template #cell-address="{ original }">
                    <a
                        v-if="original.url"
                        class="table-link"
                        :href="original.url"
                        :title="original.url"
                        target="_blank"
                        rel="noopener noreferrer"
                    >
                        <span class="table-link-text">{{ original.url }}</span>
                        <IconExternalLinkLine />
                    </a>
                    <span v-else>{{ original.path || '—' }}</span>
                </template>
                <template #cell-actions="{ original }">
                    <VButton
                        size="sm"
                        :disabled="!original.filename"
                        @click="openFile(original)"
                    >
                        <template #icon>
                            <IconEye />
                        </template>
                        查看内容
                    </VButton>
                </template>
            </VTable>
        </VCard>

        <VCard title="缓存配置" class="w-full max-w-5xl">
            <div v-if="configLoading" class="panel-loading">
                <VLoading />
            </div>

            <VAlert
                v-else-if="configLoadError"
                color="danger"
                title="读取插件配置失败"
                :description="configLoadError"
                :closable="false"
            >
                <template #actions>
                    <VButton size="sm" @click="loadConfig">重试</VButton>
                </template>
            </VAlert>

            <div v-else class="config-form">
                <div class="config-copy">
                    <label class="config-label" for="sitemap-refresh-interval">
                        自动刷新间隔
                    </label>
                    <p id="sitemap-refresh-help" class="config-help">
                        超过该间隔后，访问站点地图时会先返回旧快照，再在后台自动重建。
                    </p>
                </div>

                <div class="config-control">
                    <div class="config-input-row">
                        <div
                            class="interval-input-wrap"
                            :class="{
                                'has-error': showIntervalError,
                                'is-disabled': configSaving,
                            }"
                        >
                            <input
                                id="sitemap-refresh-interval"
                                v-model.number="intervalInput"
                                class="interval-input"
                                type="number"
                                inputmode="numeric"
                                :min="MIN_INTERVAL_HOURS"
                                :max="MAX_INTERVAL_HOURS"
                                step="1"
                                :disabled="configSaving"
                                :aria-invalid="showIntervalError"
                                :aria-describedby="
                                    showIntervalError
                                        ? 'sitemap-refresh-help sitemap-refresh-error'
                                        : 'sitemap-refresh-help'
                                "
                                @input="handleIntervalInput"
                                @keydown.enter="saveInterval"
                            />
                            <span class="input-suffix">小时</span>
                        </div>
                        <VButton
                            color="primary"
                            size="sm"
                            :loading="configSaving"
                            :disabled="!canSaveInterval"
                            @click="saveInterval"
                        >
                            保存
                        </VButton>
                    </div>
                    <p
                        v-if="showIntervalError"
                        id="sitemap-refresh-error"
                        class="config-error"
                        role="alert"
                    >
                        {{ intervalError }}
                    </p>
                    <p v-else-if="configSaveError" class="config-error" role="alert">
                        {{ configSaveError }}
                    </p>
                </div>
            </div>
        </VCard>

        <VModal
            v-if="fileModalVisible"
            :title="activeFile?.filename || '文件内容'"
            :width="920"
            :layer-closable="true"
            :mount-to-body="true"
            @close="closeFileModal"
        >
            <div class="file-panel">
                <div v-if="displayFile" class="file-meta">
                    <div class="file-meta-summary">
                        <VTag :color="displayFile.index ? 'primary' : 'neutral'" rounded>
                            {{ displayFile.index ? '站点地图索引' : '子站点地图' }}
                        </VTag>
                        <span>{{ sourceLabel(displayFile.source) }}</span>
                        <span class="meta-separator">·</span>
                        <span>{{ formatBytes(displayFile.sizeBytes) }}</span>
                        <template v-if="fileContent">
                            <span class="meta-separator">·</span>
                            <span>{{ formatNumber(modalTotalEntries) }} 条链接</span>
                        </template>
                    </div>
                    <div class="file-meta-links">
                        <code class="file-path">{{ displayFile.path }}</code>
                        <a
                            v-if="displayFile.url"
                            class="external-link"
                            :href="displayFile.url"
                            target="_blank"
                            rel="noopener noreferrer"
                        >
                            打开文件
                            <IconExternalLinkLine />
                        </a>
                    </div>
                </div>

                <VAlert
                    v-if="fileContentError && fileContent"
                    color="danger"
                    title="加载更多失败"
                    :description="fileContentError"
                    :closable="false"
                >
                    <template #actions>
                        <VButton size="sm" :loading="fileMoreLoading" @click="loadMore">
                            重试
                        </VButton>
                    </template>
                </VAlert>

                <div class="file-content">
                    <div v-if="fileContentLoading" class="panel-loading">
                        <VLoading />
                    </div>

                    <VEmpty
                        v-else-if="fileNotFound"
                        class="file-empty"
                        title="文件已不存在"
                        message="该文件可能已被新的重建结果替换，请刷新页面状态。"
                    >
                        <template #actions>
                            <VButton size="sm" @click="closeFileModal">关闭</VButton>
                        </template>
                    </VEmpty>

                    <VEmpty
                        v-else-if="!fileContent && fileContentError"
                        class="file-empty"
                        title="无法读取文件"
                        :message="fileContentError"
                    >
                        <template #actions>
                            <VButton size="sm" @click="reloadFile">重试</VButton>
                        </template>
                    </VEmpty>

                    <VEmpty
                        v-else-if="fileContent && modalRows.length === 0"
                        class="file-empty"
                        title="文件为空"
                        message="此文件当前没有可显示的链接。"
                    />

                    <VTable
                        v-else-if="modalRows.length"
                        :columns="urlTableColumns"
                        :data="modalRows"
                        row-key="rowKey"
                        sticky
                        :ui="{ root: 'file-content-scroll' }"
                    >
                        <template #cell-loc="{ original }">
                            <a
                                v-if="isHttpUrl(original.loc)"
                                class="entry-link"
                                :href="original.loc"
                                target="_blank"
                                rel="noopener noreferrer"
                            >
                                <span>{{ original.loc }}</span>
                                <IconExternalLinkLine />
                            </a>
                            <span v-else class="entry-text">{{ original.loc || '—' }}</span>
                        </template>
                        <template #cell-modified="{ original }">
                            <time
                                v-if="original.lastModified"
                                :datetime="original.lastModified"
                                :title="original.lastModified"
                            >
                                {{ formatLastModified(original.lastModified) }}
                            </time>
                            <span v-else>—</span>
                        </template>
                    </VTable>
                </div>
            </div>

            <template #footer>
                <div class="file-modal-footer">
                    <span class="file-count">{{ fileFooterSummary }}</span>
                    <div class="file-footer-actions">
                        <VButton size="sm" @click="closeFileModal">关闭</VButton>
                        <VButton
                            v-if="modalHasMore"
                            color="primary"
                            size="sm"
                            :loading="fileMoreLoading"
                            :disabled="fileContentLoading"
                            @click="loadMore"
                        >
                            加载更多
                        </VButton>
                    </div>
                </div>
            </template>
        </VModal>
    </div>
</template>

<style scoped>
@layer halo-plugins.PluginSitemap {
    .sitemap-console {
        box-sizing: border-box;
        display: flex;
        align-items: flex-start;
        flex-direction: column;
        gap: 16px;
        width: 100%;
        margin: 0;
        padding: 20px 24px 28px;
        color: var(--ui-color-foreground, #1f2937);
        font-size: 14px;
        line-height: 1.5;
    }

    .sitemap-console *,
    .sitemap-console *::before,
    .sitemap-console *::after {
        box-sizing: border-box;
    }

    .card-header-meta {
        display: inline-block;
        color: var(--ui-color-foreground-muted, #667085);
        font-size: 12px;
        line-height: 1.2;
        white-space: nowrap;
    }

    .panel-loading {
        display: flex;
        align-items: center;
        justify-content: center;
        min-height: 140px;
        color: var(--ui-color-foreground-muted, #667085);
    }

    .status-body {
        display: flex;
        flex-direction: column;
        min-width: 0;
    }

    .status-overview {
        display: flex;
        flex-wrap: wrap;
        align-items: flex-start;
        justify-content: space-between;
        gap: 14px 24px;
    }

    .status-info {
        flex: 1 1 320px;
        min-width: 0;
    }

    .status-topline {
        display: flex;
        flex-wrap: wrap;
        align-items: center;
        gap: 8px 12px;
        min-width: 0;
    }

    .status-pill {
        display: inline-flex;
        align-items: center;
        gap: 7px;
        padding: 3px 10px;
        border-radius: 999px;
        font-size: 12px;
        font-weight: 600;
        line-height: 1.4;
        white-space: nowrap;
    }

    .status-pill--success {
        color: var(--ui-color-success-strong, #027a48);
        background: var(--ui-color-success-soft, #ecfdf3);
    }

    .status-pill--warning {
        color: var(--ui-color-warning-strong, #b54708);
        background: var(--ui-color-warning-soft, #fffaeb);
    }

    .status-pill--neutral {
        color: var(--ui-color-neutral-strong, #475467);
        background: var(--ui-color-neutral-soft, #f2f4f7);
    }

    .status-dot {
        flex: none;
        width: 7px;
        height: 7px;
        border-radius: 999px;
        background: currentColor;
    }

    .status-dot--pulsing {
        animation: PluginSitemap-status-pulse 1.4s ease-out infinite;
    }

    @keyframes PluginSitemap-status-pulse {
        0% {
            box-shadow: 0 0 0 0 currentColor;
            opacity: 1;
        }

        70% {
            box-shadow: 0 0 0 5px transparent;
            opacity: 0.75;
        }

        100% {
            box-shadow: 0 0 0 0 transparent;
            opacity: 1;
        }
    }

    .external-link {
        display: inline-flex;
        align-items: center;
        gap: 4px;
        min-width: 0;
        color: var(--ui-color-link, #2563eb);
        font-size: 13px;
        text-decoration: none;
    }

    .external-link:hover {
        text-decoration: underline;
    }

    .external-link :deep(svg) {
        flex: none;
        font-size: 14px;
    }

    .status-url {
        max-width: 100%;
        overflow-wrap: anywhere;
    }

    .status-url-text {
        min-width: 0;
    }

    .status-description {
        margin: 8px 0 0;
        color: var(--ui-color-foreground-muted, #667085);
        font-size: 13px;
        line-height: 1.55;
    }

    .status-actions {
        display: flex;
        flex: none;
        flex-wrap: wrap;
        align-items: center;
        gap: 8px;
    }

    .status-metrics {
        display: grid;
        grid-template-columns: repeat(4, minmax(0, 1fr));
        gap: 10px;
        margin-top: 16px;
    }

    .metric {
        min-width: 0;
        padding: 10px 12px;
        border: 1px solid var(--ui-color-border, #eaecf0);
        border-radius: var(--ui-radius-lg, 8px);
        background: var(--ui-color-surface-subtle, #f9fafb);
    }

    .metric-label {
        display: block;
        color: var(--ui-color-foreground-muted, #667085);
        font-size: 12px;
        line-height: 1.35;
    }

    .metric-value {
        display: flex;
        align-items: baseline;
        gap: 3px;
        margin-top: 3px;
        color: var(--ui-color-foreground, #101828);
        font-size: 19px;
        font-weight: 600;
        line-height: 1.3;
        font-variant-numeric: tabular-nums;
        letter-spacing: -0.01em;
    }

    .metric-value--small {
        font-size: 16px;
    }

    .metric-unit {
        color: var(--ui-color-foreground-muted, #667085);
        font-size: 12px;
        font-weight: 400;
        letter-spacing: 0;
    }

    .status-times {
        display: flex;
        flex-wrap: wrap;
        gap: 6px 24px;
        margin-top: 12px;
        padding-top: 12px;
        border-top: 1px dashed var(--ui-color-border, #eaecf0);
    }

    .time-item {
        display: inline-flex;
        flex-wrap: wrap;
        align-items: baseline;
        gap: 6px;
        font-size: 12px;
        line-height: 1.5;
    }

    .time-label {
        color: var(--ui-color-foreground-muted, #667085);
    }

    .time-value {
        color: var(--ui-color-foreground-secondary, #344054);
        font-variant-numeric: tabular-nums;
    }

    .time-value--expired {
        color: var(--ui-color-warning-strong, #b54708);
        font-weight: 600;
    }

    .expired-hint {
        padding: 0 6px;
        border-radius: var(--ui-radius-sm, 4px);
        color: var(--ui-color-warning-strong, #b54708);
        background: var(--ui-color-warning-soft, #fffaeb);
        font-weight: 600;
    }

    .status-alert {
        margin-top: 12px;
    }

    .failure-time {
        display: block;
        margin-bottom: 3px;
        font-variant-numeric: tabular-nums;
        opacity: 0.85;
    }

    .failure-message {
        margin: 0;
        overflow-wrap: anywhere;
        white-space: pre-wrap;
    }

    .files-empty {
        margin-top: 24px;
        margin-bottom: 24px;
        padding-right: 16px;
        padding-left: 16px;
    }

    .file-name {
        display: inline-block;
        padding: 2px 6px;
        border-radius: var(--ui-radius-sm, 4px);
        color: var(--ui-color-foreground, #101828);
        background: var(--ui-color-surface-muted, #f2f4f7);
        font-family:
            ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, 'Liberation Mono', 'Courier New',
            monospace;
        font-size: 12px;
        line-height: 1.4;
        white-space: nowrap;
    }

    .table-link {
        display: inline-flex;
        align-items: center;
        gap: 4px;
        max-width: 280px;
        color: var(--ui-color-link, #2563eb);
        text-decoration: none;
        vertical-align: middle;
    }

    .table-link-text {
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
    }

    .table-link:hover .table-link-text {
        text-decoration: underline;
    }

    .table-link :deep(svg) {
        flex: none;
        font-size: 13px;
    }

    .config-form {
        display: flex;
        flex-wrap: wrap;
        align-items: flex-start;
        justify-content: space-between;
        gap: 16px 28px;
    }

    .config-copy {
        flex: 1 1 320px;
        min-width: 0;
    }

    .config-label {
        display: block;
        color: var(--ui-color-foreground, #101828);
        font-size: 14px;
        font-weight: 600;
        line-height: 1.4;
    }

    .config-help {
        margin: 6px 0 0;
        color: var(--ui-color-foreground-muted, #667085);
        font-size: 12px;
        line-height: 1.55;
    }

    .config-control {
        display: flex;
        flex: 0 1 320px;
        flex-direction: column;
        gap: 6px;
        min-width: 240px;
    }

    .config-input-row {
        display: flex;
        align-items: center;
        gap: 8px;
    }

    .interval-input-wrap {
        display: flex;
        flex: 1 1 auto;
        align-items: center;
        height: var(--ui-control-height-md, 2rem);
        min-width: 0;
        padding: 0 10px;
        border: 1px solid var(--ui-color-input, #d0d5dd);
        border-radius: var(--ui-radius-md, 6px);
        background: var(--ui-color-surface, #fff);
        transition:
            border-color 0.15s ease,
            box-shadow 0.15s ease;
    }

    .interval-input-wrap:focus-within {
        border-color: var(--ui-color-primary, #2563eb);
        box-shadow: 0 0 0 3px var(--ui-color-primary-soft, rgba(37, 99, 235, 0.12));
    }

    .interval-input-wrap.has-error {
        border-color: var(--ui-color-danger, #d92d20);
    }

    .interval-input-wrap.has-error:focus-within {
        box-shadow: 0 0 0 3px var(--ui-color-danger-soft, rgba(217, 45, 32, 0.12));
    }

    .interval-input-wrap.is-disabled {
        background: var(--ui-color-surface-subtle, #f9fafb);
        opacity: 0.7;
    }

    .interval-input {
        width: 100%;
        min-width: 0;
        height: 100%;
        padding: 0;
        border: 0;
        outline: 0;
        color: var(--ui-color-foreground, #101828);
        background: transparent;
        font-size: 14px;
        font-variant-numeric: tabular-nums;
        line-height: 1.4;
        appearance: textfield;
    }

    .interval-input::-webkit-inner-spin-button,
    .interval-input::-webkit-outer-spin-button {
        margin: 0;
        appearance: none;
    }

    .interval-input:disabled {
        cursor: not-allowed;
    }

    .input-suffix {
        flex: none;
        color: var(--ui-color-foreground-muted, #667085);
        font-size: 12px;
        line-height: 1;
        white-space: nowrap;
    }

    .config-error {
        margin: 0;
        color: var(--ui-color-danger-strong, #d92d20);
        font-size: 12px;
        line-height: 1.4;
    }

    .file-panel {
        display: flex;
        flex-direction: column;
        gap: 12px;
        height: min(580px, calc(100vh - 13rem));
        min-height: 0;
    }

    .file-meta {
        display: flex;
        flex-direction: column;
        gap: 6px;
        flex: none;
        min-width: 0;
    }

    .file-meta-summary {
        display: flex;
        flex-wrap: wrap;
        align-items: center;
        gap: 6px;
        color: var(--ui-color-foreground-secondary, #475467);
        font-size: 12px;
    }

    .file-meta-summary :deep(.tag-wrapper) {
        cursor: default;
    }

    .meta-separator {
        color: var(--ui-color-foreground-subtle, #98a2b3);
    }

    .file-meta-links {
        display: flex;
        flex-wrap: wrap;
        align-items: center;
        gap: 6px 12px;
        min-width: 0;
    }

    .file-path {
        min-width: 0;
        overflow-wrap: anywhere;
        color: var(--ui-color-foreground-secondary, #475467);
        font-family:
            ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, 'Liberation Mono', 'Courier New',
            monospace;
        font-size: 12px;
    }

    .file-content {
        display: flex;
        flex: 1;
        flex-direction: column;
        min-height: 0;
        border: 1px solid var(--ui-color-border, #eaecf0);
        border-radius: var(--ui-radius-lg, 8px);
        background: var(--ui-color-surface, #fff);
        overflow: hidden;
    }

    .file-content .panel-loading {
        flex: 1;
    }

    .file-empty {
        margin-top: 20px;
        margin-bottom: 20px;
        padding-right: 16px;
        padding-left: 16px;
    }

    .file-content-scroll {
        flex: 1;
        min-height: 0;
        overflow: auto;
    }

    .file-content :deep(.index-cell) {
        color: var(--ui-color-foreground-subtle, #98a2b3);
        font-variant-numeric: tabular-nums;
    }

    .file-content :deep(.modified-cell) {
        font-variant-numeric: tabular-nums;
    }

    .file-content :deep(.entry-url-cell) {
        white-space: normal !important;
    }

    .entry-link {
        display: inline-flex;
        align-items: flex-start;
        gap: 4px;
        color: var(--ui-color-link, #2563eb);
        text-decoration: none;
        word-break: break-all;
    }

    .entry-link:hover {
        text-decoration: underline;
    }

    .entry-link :deep(svg) {
        flex: none;
        margin-top: 3px;
        font-size: 13px;
    }

    .entry-text {
        word-break: break-all;
    }

    .file-modal-footer {
        display: flex;
        flex-wrap: wrap;
        align-items: center;
        justify-content: space-between;
        gap: 10px 16px;
    }

    .file-count {
        color: var(--ui-color-foreground-muted, #667085);
        font-size: 12px;
        font-variant-numeric: tabular-nums;
    }

    .file-footer-actions {
        display: flex;
        flex-wrap: wrap;
        gap: 8px;
        margin-left: auto;
    }

    @media (max-width: 760px) {
        .sitemap-console {
            gap: 12px;
            padding: 14px 12px 20px;
        }

        .status-metrics {
            grid-template-columns: repeat(2, minmax(0, 1fr));
        }

        .status-actions {
            width: 100%;
        }

        .config-control {
            flex: 1 1 100%;
            min-width: 0;
        }
    }

    @media (max-width: 420px) {
        .card-header-meta {
            max-width: 150px;
            overflow: hidden;
            text-overflow: ellipsis;
        }

        .status-actions :deep(.btn) {
            flex: 1 1 auto;
        }

        .file-footer-actions {
            width: 100%;
        }

        .file-footer-actions :deep(.btn) {
            flex: 1 1 auto;
        }
    }
}
</style>
