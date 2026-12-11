package com.jerreader.android.reader

import android.content.Context
import org.readium.adapter.pdfium.document.PdfiumDocumentFactory
import org.readium.r2.shared.publication.Layout
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.asset.Asset
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser

class ReadiumEnvironment(context: Context) {
    private val httpClient = DefaultHttpClient()

    val assetRetriever = AssetRetriever(context.contentResolver, httpClient)

    val publicationOpener = PublicationOpener(
        publicationParser = DefaultPublicationParser(
            context = context,
            assetRetriever = assetRetriever,
            httpClient = httpClient,
            pdfFactory = PdfiumDocumentFactory(context)
        )
    )

    /**
     * Opens [asset] with the root-style normalization applied.
     *
     * Readium 3.4.0 declares `PublicationOpener(onCreatePublication = ...)` but
     * never invokes it: its `open()` calls the per-call lambda twice instead.
     * The transformation therefore has to be passed here. The lambda is
     * idempotent because of that double invocation (and stays correct if a
     * later Readium version starts honoring the constructor parameter).
     */
    suspend fun openPublication(
        asset: Asset,
        allowUserInteraction: Boolean
    ): Try<Publication, PublicationOpener.OpenError> =
        publicationOpener.open(
            asset = asset,
            allowUserInteraction = allowUserInteraction,
            onCreatePublication = {
                // ReadiumCSS only injects its own root style for reflowable
                // publications; leave fixed-layout documents untouched.
                if (manifest.metadata.layout != Layout.FIXED &&
                    container !is HtmlRootStyleNormalizingContainer
                ) {
                    container = HtmlRootStyleNormalizingContainer(container)
                }
            }
        )
}
