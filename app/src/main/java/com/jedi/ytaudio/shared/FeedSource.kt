package com.jedi.ytaudio

import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * 홈 화면 목록의 원천: 유튜브 채널(최신 영상) / 재생목록 / 검색어.
 * 안드로이드 의존성이 없어 CI 확인 프로그램에서도 그대로 돌린다.
 */
object FeedSource {
    enum class Kind { CHANNEL, PLAYLIST, SEARCH }
    data class Item(val id: String, val title: String, val channel: String, val duration: Long)
    data class Page1(val title: String, val avatar: String?, val items: List<Item>, val more: (() -> PageN)?)
    data class PageN(val items: List<Item>, val more: (() -> PageN)?)

    private val yt: StreamingService get() = ServiceList.YouTube

    /** 링크 → (종류, 정리된 주소). 유튜브 채널/재생목록이 아니면 null */
    fun classify(text: String): Pair<Kind, String>? {
        val t = text.trim()
        Regex("""[?&]list=([A-Za-z0-9_-]+)""").find(t)?.let { m ->
            if (!t.contains("watch?") || t.contains("/playlist")) return Kind.PLAYLIST to "https://www.youtube.com/playlist?list=${m.groupValues[1]}"
        }
        Regex("""(?:youtube\.com)/(@[^/?#\s]+)""").find(t)?.let { return Kind.CHANNEL to "https://www.youtube.com/${it.groupValues[1]}" }
        Regex("""(?:youtube\.com)/(channel/UC[A-Za-z0-9_-]+|c/[^/?#\s]+|user/[^/?#\s]+)""").find(t)?.let {
            return Kind.CHANNEL to "https://www.youtube.com/${it.groupValues[1]}"
        }
        return null
    }

    /** 1분 이하 쇼츠는 노래가 아니라 빼고, 같은 영상은 한 번만 */
    private fun items(list: List<InfoItem>, dropShorts: Boolean): List<Item> = list.filterIsInstance<StreamInfoItem>()
        .filter { !dropShorts || !(it.isShortFormContent || it.duration in 1..60) }
        .mapNotNull { s ->
            val id = runCatching { yt.streamLHFactory.getId(s.url) }.getOrNull() ?: return@mapNotNull null
            Item(id, s.name ?: id, s.uploaderName ?: "", s.duration.coerceAtLeast(0))
        }.distinctBy { it.id }

    fun load(kind: Kind, target: String, dropShorts: Boolean = true): Page1 = when (kind) {
        Kind.CHANNEL -> {
            val ch = ChannelInfo.getInfo(yt, target)
            val tab: ListLinkHandler = ch.tabs.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters }
                ?: throw IllegalStateException("채널에 동영상 탭이 없습니다")
            val info = ChannelTabInfo.getInfo(yt, tab)
            Page1(ch.name, ch.avatars.maxByOrNull { it.height }?.url, items(info.relatedItems, dropShorts),
                info.nextPage?.let { p -> { channelMore(tab, p, dropShorts) } })
        }
        Kind.PLAYLIST -> {
            val info = PlaylistInfo.getInfo(yt, target)
            Page1(info.name, info.thumbnails.maxByOrNull { it.height }?.url, items(info.relatedItems, dropShorts),
                info.nextPage?.let { p -> { playlistMore(target, p, dropShorts) } })
        }
        Kind.SEARCH -> throw IllegalArgumentException("검색어는 앱의 검색으로")
    }

    private fun channelMore(tab: ListLinkHandler, page: Page, dropShorts: Boolean): PageN {
        val r = ChannelTabInfo.getMoreItems(yt, tab, page)
        return PageN(items(r.items, dropShorts), r.nextPage?.takeIf { r.hasNextPage() }?.let { p -> { channelMore(tab, p, dropShorts) } })
    }

    private fun playlistMore(url: String, page: Page, dropShorts: Boolean): PageN {
        val r = PlaylistInfo.getMoreItems(yt, url, page)
        return PageN(items(r.items, dropShorts), r.nextPage?.takeIf { r.hasNextPage() }?.let { p -> { playlistMore(url, p, dropShorts) } })
    }
}
