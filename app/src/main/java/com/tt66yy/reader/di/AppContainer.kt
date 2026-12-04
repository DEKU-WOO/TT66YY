package com.tt66yy.reader.di

import android.content.Context
import com.tt66yy.reader.data.local.DomainPreferences
import com.tt66yy.reader.data.local.TT66YYDatabase
import com.tt66yy.reader.data.network.DomainManager
import com.tt66yy.reader.data.network.NetworkClientFactory
import com.tt66yy.reader.data.network.T66yHttpClient
import com.tt66yy.reader.data.parser.BoardParser
import com.tt66yy.reader.data.parser.MirrorDiscoveryParser
import com.tt66yy.reader.data.parser.SearchParser
import com.tt66yy.reader.data.parser.ThreadDetailParser
import com.tt66yy.reader.data.repository.PreviewPrefetchManager
import com.tt66yy.reader.data.repository.T66yRepository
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

    val domainManager: DomainManager by lazy {
        DomainManager(domainPreferences = domainPreferences)
    }

    val networkClientFactory: NetworkClientFactory by lazy {
        NetworkClientFactory(domainManager = domainManager)
    }

    val htmlOkHttpClient: OkHttpClient
        get() = networkClientFactory.htmlClient

    val imageOkHttpClient: OkHttpClient
        get() = networkClientFactory.imageClient

    val httpClient: T66yHttpClient by lazy {
        T66yHttpClient(
            htmlClient = htmlOkHttpClient,
            domainManager = domainManager,
        )
    }

    val database: TT66YYDatabase by lazy {
        TT66YYDatabase.create(appContext)
    }

    val mirrorDiscoveryParser: MirrorDiscoveryParser by lazy {
        MirrorDiscoveryParser(
            httpClient = httpClient,
            domainManager = domainManager,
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

    val previewPrefetchManager: PreviewPrefetchManager by lazy {
        PreviewPrefetchManager(
            previewCacheDao = database.previewCacheDao(),
            httpClient = httpClient,
            json = json,
        )
    }

    val repository: T66yRepository by lazy {
        T66yRepository(
            domainManager = domainManager,
            httpClient = httpClient,
            mirrorDiscoveryParser = mirrorDiscoveryParser,
            boardParser = boardParser,
            threadDetailParser = threadDetailParser,
            searchParser = searchParser,
            previewPrefetchManager = previewPrefetchManager,
        )
    }
}
