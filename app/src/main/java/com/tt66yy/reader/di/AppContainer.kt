package com.tt66yy.reader.di

import android.content.Context
import com.tt66yy.reader.data.local.CacheMaintenanceManager
import com.tt66yy.reader.data.local.DomainPreferences
import com.tt66yy.reader.data.local.ImageSaver
import com.tt66yy.reader.data.local.SettingsPreferences
import com.tt66yy.reader.data.local.TT66YYDatabase
import com.tt66yy.reader.data.local.ThumbnailStore
import com.tt66yy.reader.data.network.BtTorrentDownloader
import com.tt66yy.reader.data.network.DomainManager
import com.tt66yy.reader.data.network.NetworkClientFactory
import com.tt66yy.reader.data.network.T66yAuthClient
import com.tt66yy.reader.data.network.T66yHttpClient
import com.tt66yy.reader.data.network.WebViewMirrorFallback
import com.tt66yy.reader.data.parser.BoardParser
import com.tt66yy.reader.data.parser.HashSearchParser
import com.tt66yy.reader.data.parser.MirrorDiscoveryParser
import com.tt66yy.reader.data.parser.SearchParser
import com.tt66yy.reader.data.parser.ThreadDetailParser
import com.tt66yy.reader.data.repository.PreviewPrefetchManager
import com.tt66yy.reader.data.repository.T66yRepository
import com.tt66yy.reader.data.update.AppUpdateManager
import com.tt66yy.reader.data.webdav.WebDavClient
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/**
 * 极简手写单例依赖容器，由 [com.tt66yy.reader.TT66YYApplication] 持有。
 */
class AppContainer(context: Context) {
    private val appContext: Context = context.applicationContext

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    val domainPreferences: DomainPreferences by lazy {
        DomainPreferences(context = appContext, json = json)
    }

    val settingsPreferences: SettingsPreferences by lazy {
        SettingsPreferences(context = appContext, json = json)
    }

    val domainManager: DomainManager by lazy {
        DomainManager(domainPreferences = domainPreferences)
    }

    val networkClientFactory: NetworkClientFactory by lazy {
        NetworkClientFactory(
            domainManager = domainManager,
            settingsPreferences = settingsPreferences,
        )
    }

    val htmlOkHttpClient: OkHttpClient
        get() = networkClientFactory.htmlClient

    val externalHtmlOkHttpClient: OkHttpClient
        get() = networkClientFactory.externalHtmlClient

    val imageOkHttpClient: OkHttpClient
        get() = networkClientFactory.imageClient

    val httpClient: T66yHttpClient by lazy {
        T66yHttpClient(
            htmlClient = htmlOkHttpClient,
            externalHtmlClient = externalHtmlOkHttpClient,
            domainManager = domainManager,
        )
    }

    val webViewMirrorFallback: WebViewMirrorFallback by lazy {
        WebViewMirrorFallback(appContext = appContext)
    }

    val database: TT66YYDatabase by lazy {
        TT66YYDatabase.create(appContext)
    }

    val thumbnailStore: ThumbnailStore by lazy {
        ThumbnailStore(
            thumbnailDao = database.thumbnailDao(),
            imageOkHttpClient = imageOkHttpClient,
        )
    }

    val cacheMaintenanceManager: CacheMaintenanceManager by lazy {
        CacheMaintenanceManager(
            appContext = appContext,
            previewCacheDao = database.previewCacheDao(),
            thumbnailDao = database.thumbnailDao(),
            readerTextCacheDao = database.readerTextCacheDao(),
            thumbnailStore = thumbnailStore,
            settingsPreferences = settingsPreferences,
        )
    }

    val mirrorDiscoveryParser: MirrorDiscoveryParser by lazy {
        MirrorDiscoveryParser(
            httpClient = httpClient,
            domainManager = domainManager,
            webViewMirrorFallback = webViewMirrorFallback,
        )
    }

    val boardParser: BoardParser by lazy {
        BoardParser(httpClient = httpClient)
    }

    val threadDetailParser: ThreadDetailParser by lazy {
        ThreadDetailParser(httpClient = httpClient)
    }

    val searchParser: SearchParser by lazy {
        SearchParser(httpClient = httpClient)
    }

    val hashSearchParser: HashSearchParser by lazy {
        HashSearchParser(httpClient = httpClient)
    }

    val previewPrefetchManager: PreviewPrefetchManager by lazy {
        PreviewPrefetchManager(
            previewCacheDao = database.previewCacheDao(),
            thumbnailDao = database.thumbnailDao(),
            thumbnailStore = thumbnailStore,
            httpClient = httpClient,
            json = json,
        )
    }

    val authClient: T66yAuthClient by lazy {
        T66yAuthClient(
            appContext = appContext,
            httpClient = httpClient,
            cookieJar = networkClientFactory.cookieJar,
            settingsPreferences = settingsPreferences,
        )
    }

    val webDavClient: WebDavClient by lazy {
        WebDavClient()
    }

    val btTorrentDownloader: BtTorrentDownloader by lazy {
        BtTorrentDownloader(
            appContext = appContext,
            settingsPreferences = settingsPreferences,
            webDavClient = webDavClient,
        )
    }

    val imageSaver: ImageSaver by lazy {
        ImageSaver(
            appContext = appContext,
            imageOkHttpClient = imageOkHttpClient,
        )
    }

    val appUpdateManager: AppUpdateManager by lazy {
        AppUpdateManager()
    }

    val repository: T66yRepository by lazy {
        T66yRepository(
            domainManager = domainManager,
            httpClient = httpClient,
            mirrorDiscoveryParser = mirrorDiscoveryParser,
            boardParser = boardParser,
            threadDetailParser = threadDetailParser,
            searchParser = searchParser,
            hashSearchParser = hashSearchParser,
            previewPrefetchManager = previewPrefetchManager,
            thumbnailStore = thumbnailStore,
            historyDao = database.historyDao(),
            readerTextCacheDao = database.readerTextCacheDao(),
            json = json,
            authClient = authClient,
            webDavClient = webDavClient,
            btTorrentDownloader = btTorrentDownloader,
            imageSaver = imageSaver,
            settingsPreferences = settingsPreferences,
            cacheMaintenanceManager = cacheMaintenanceManager,
            appUpdateManager = appUpdateManager,
        )
    }
}
