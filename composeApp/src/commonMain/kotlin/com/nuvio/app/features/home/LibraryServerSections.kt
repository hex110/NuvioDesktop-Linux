package com.nuvio.app.features.home

import co.touchlab.kermit.Logger
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.servers.serverFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * One row per selected library of every enabled media server, for the Library tab (upstream's
 * `loadServerShelves` in LibraryServerContent.kt). A library that fails or is empty is left out,
 * and so is a server shown in the Local Library, whose titles are in the local rows already.
 */
internal suspend fun loadLibraryServerSections(): List<HomeCatalogSection> = coroutineScope {
    val linked = com.nuvio.app.features.locallibrary.LocalLibraryRepository.uiState.value.linkedServers
    ServerCatalog.libraries().filterNot { it.connection.id in linked }.map { ref ->
        async {
            try {
                ServerCatalog.librarySection(ref, LIBRARY_SERVER_SHELF_LIMIT)
                    .takeIf { it.items.isNotEmpty() }
                    ?.copy(key = "$LIBRARY_SERVER_ROW_KEY_PREFIX${ref.connection.id}_${ref.library.id}")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Logger.withTag("LibraryServers").w { "${ref.title}: ${error.serverFailure()}" }
                null
            }
        }
    }.awaitAll().filterNotNull()
}

internal fun HomeCatalogSection.isLibraryServerRow(): Boolean = key.startsWith(LIBRARY_SERVER_ROW_KEY_PREFIX)

/**
 * [section] with the server's next page added (titles it already shows are not repeated), or null
 * when there is nothing more to read or the read failed. HomeScreen stops a failed row where it is;
 * it is read afresh the next time the Library's server rows reload.
 */
internal suspend fun loadMoreLibraryServerSection(section: HomeCatalogSection): HomeCatalogSection? {
    val target = section.target as? CatalogTarget.Server ?: return null
    val skip = section.nextSkip ?: return null
    val page = try {
        ServerCatalog.page(target, skip = skip, limit = LIBRARY_SERVER_PAGE_SIZE)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Logger.withTag("LibraryServers").w { "${section.title} page at $skip: ${error.serverFailure()}" }
        return null
    }
    val shown = section.items.mapTo(HashSet()) { "${it.type}:${it.id}" }
    val added = page.items.filter { shown.add("${it.type}:${it.id}") }
    return section.copy(
        items = section.items + added,
        availableItemCount = section.availableItemCount + page.rawItemCount,
        hasMore = page.nextSkip != null,
        nextSkip = page.nextSkip,
        isLoadingMore = false,
    )
}

private const val LIBRARY_SERVER_SHELF_LIMIT = 18
private const val LIBRARY_SERVER_PAGE_SIZE = 40
private const val LIBRARY_SERVER_ROW_KEY_PREFIX = "library_server_"
