package dev.echo.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.echo.player.data.Library
import dev.echo.player.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val HeroHeight = 420.dp

/** An artist: their photo melting into the page, the songs most listened to, albums and singles. */
@Composable
fun ArtistScreen(
    name: String,
    artists: Artists,
    playingId: String?,
    soundOn: Boolean,
    onBack: () -> Unit,
    onPlay: (Track, List<Track>) -> Unit,
    onAlbum: (CatalogAlbum) -> Unit,
    menu: @Composable ColumnScope.(Track, close: () -> Unit) -> Unit,
    bottomInset: Dp = 0.dp,
    mores: ArtistMores? = null,
    library: Library? = null,
    /** Music files on this computer: those by the artist are shown among the listener's own. */
    files: List<Track> = emptyList(),
    onArtist: (String) -> Unit = {},
    onClip: (Track) -> Unit = {},
) {
    LaunchedEffect(name) { artists.open(name) }
    val page = artists.page(name) ?: ArtistPage(name)
    val language = Lang.current.code
    // After the songs, which matter more and are asked of the same places.
    if (mores != null && !page.searching) LaunchedEffect(page.name, page.id, language) { mores.load(page.name, page.id, language, page.popular.map { it.title }) }
    val more = mores?.pages?.collectAsState()?.value?.get(ArtistMores.key(page.name, language)) ?: ArtistMore()
    val yours = if (library != null) yoursBy(page.name, library, files) else emptyList()
    var allYours by remember(name) { mutableStateOf(false) }
    val list = rememberLazyListState()
    val (singles, albums) = remember(page.albums) { page.albums.partition { it.single } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().smoothWheel(list).testTag("artist"),
            state = list,
            contentPadding = PaddingValues(bottom = bottomInset + 32.dp),
        ) {
            item(key = "hero") { Hero(page, onBack, onPlay) }
            if (page.popular.isNotEmpty() || page.searching) item(key = "popular") {
                SectionTitle(S.artistPopular, Modifier.padding(horizontal = PagePadding))
            }
            items(page.popular, key = { it.id }) { track ->
                Box(Modifier.padding(horizontal = PagePadding - 8.dp).widthIn(max = PageMaxWidth + 16.dp)) {
                    TrackRow(track, track.id == playingId, soundOn = soundOn, onClick = { onPlay(track, page.popular) }) { close -> menu(track, close) }
                }
            }
            if (page.searching) item(key = "searching") { Note(S.artistSearching) }
            if (page.failed) item(key = "failed") { Note(S.artistNotFound) }
            if (yours.isNotEmpty()) {
                item(key = "yours") { SectionTitle(S.artistYours, Modifier.padding(horizontal = PagePadding)) }
                items(if (allYours) yours else yours.take(YOURS_SHOWN), key = { "yours|" + it.id }) { track ->
                    Box(Modifier.padding(horizontal = PagePadding - 8.dp).widthIn(max = PageMaxWidth + 16.dp)) {
                        TrackRow(track, track.id == playingId, soundOn = soundOn, onClick = { onPlay(track, yours) }) { close -> menu(track, close) }
                    }
                }
                if (yours.size > YOURS_SHOWN) item(key = "yours-more") {
                    TextLink(if (allYours) S.showLess else S.showMore, Modifier.padding(horizontal = PagePadding, vertical = 8.dp)) { allYours = !allYours }
                }
            }
            if (albums.isNotEmpty()) item(key = "albums") { AlbumRow(S.artistAlbums, albums, "artist-albums", onAlbum) }
            if (singles.isNotEmpty()) item(key = "singles") { AlbumRow(S.artistSingles, singles, "artist-singles", onAlbum) }
            more.clips?.takeIf { it.isNotEmpty() }?.let { item(key = "clips") { ClipRow(it, onClip) } }
            more.similar?.takeIf { it.isNotEmpty() }?.let { item(key = "similar") { SimilarRow(it, onArtist) } }
            more.about?.let { item(key = "about") { About(it) } }
        }
        PageScrollbar(rememberScrollbarAdapter(list), bottomInset)
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = Ink.Muted,
        modifier = Modifier.padding(horizontal = PagePadding, vertical = 14.dp).testTag("artist-note"),
    )
}

/** The photo on the right fades into the page, so the name sits on calm ground whatever the picture. */
@Composable
private fun Hero(page: ArtistPage, onBack: () -> Unit, onPlay: (Track, List<Track>) -> Unit) {
    Box(Modifier.fillMaxWidth().height(if (page.picture != null) HeroHeight else 260.dp)) {
        if (page.picture != null) {
            AsyncImage(
                model = page.picture,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                colorFilter = Grayscale,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .width(640.dp)
                    .height(HeroHeight)
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            Brush.horizontalGradient(0f to Color.Transparent, 0.55f to Color.Black),
                            blendMode = BlendMode.DstIn,
                        )
                        drawRect(
                            Brush.verticalGradient(0.45f to Color.Black, 1f to Color.Transparent),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                    .testTag("artist-photo"),
            )
        }
        IconAction(
            AppIcons.Back, S.back,
            modifier = Modifier.padding(start = PagePadding, top = 20.dp),
            tint = Ink.Text, onClick = onBack,
        )
        Column(Modifier.align(Alignment.BottomStart).padding(start = PagePadding, end = PagePadding, bottom = 12.dp).widthIn(max = 720.dp)) {
            Text(
                page.name,
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 60.sp, lineHeight = 64.sp, letterSpacing = (-1.8).sp),
                color = Ink.Text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("artist-name"),
            )
            Spacer(Modifier.height(20.dp))
            // Room for the buttons from the start, so the page doesn't jump when songs come.
            Row(Modifier.height(40.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (page.popular.isNotEmpty()) {
                    CapsuleButton(S.listen, AppIcons.Play, primary = true) { onPlay(page.popular.first(), page.popular) }
                    CapsuleButton(S.shuffle, AppIcons.Shuffle) {
                        val shuffled = page.popular.shuffled()
                        onPlay(shuffled.first(), shuffled)
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumRow(title: String, albums: List<CatalogAlbum>, tag: String, onAlbum: (CatalogAlbum) -> Unit) {
    Column(Modifier.padding(horizontal = PagePadding)) {
        SectionTitle(title)
        val row = rememberLazyListState()
        LazyRow(
            Modifier.dragToScroll(row).testTag(tag),
            state = row,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            items(albums, key = { it.id }) { album -> AlbumTile(album) { onAlbum(album) } }
        }
        GlassScrollbar(rememberScrollbarAdapter(row), Modifier.padding(top = 6.dp), vertical = false)
    }
}

private const val YOURS_SHOWN = 5

/** Worked out off the UI thread: a library can hold thousands of songs. */
@Composable
private fun yoursBy(name: String, library: Library, files: List<Track>): List<Track> {
    val favorites by library.favorites.collectAsState()
    val playlists by library.playlists.collectAsState()
    val stats by library.stats.collectAsState()
    val out by produceState(emptyList<Track>(), name, favorites, playlists, stats, files) {
        value = withContext(Dispatchers.Default) { ArtistMores.yours(name, favorites, files, playlists, stats) }
    }
    return out
}

@Composable
private fun TextLink(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
        color = Ink.Text,
        modifier = modifier.tappable(onClick = onClick),
    )
}

@Composable
private fun ClipRow(clips: List<Track>, onClip: (Track) -> Unit) {
    Column(Modifier.padding(horizontal = PagePadding)) {
        SectionTitle(S.artistClips)
        Text(S.artistClipsHint, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
        val row = rememberLazyListState()
        LazyRow(
            Modifier.dragToScroll(row).testTag("artist-clips"),
            state = row,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            items(clips, key = { it.id }) { clip ->
                val source = remember { MutableInteractionSource() }
                Column(Modifier.width(272.dp).tappable(pressed = 0.97f, source = source, onClick = { onClip(clip) }).testTag("clip")) {
                    Box(Modifier.width(272.dp).height(153.dp).clip(RoundedCornerShape(12.dp)).background(Ink.Raised)) {
                        AsyncImage(clip.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, colorFilter = Grayscale)
                        Text(
                            formatTime(clip.durationSec),
                            Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.bodySmall.merge(Figures),
                            color = Color.White,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(clip.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        GlassScrollbar(rememberScrollbarAdapter(row), Modifier.padding(top = 6.dp), vertical = false)
    }
}

@Composable
private fun SimilarRow(similar: List<SimilarArtist>, onArtist: (String) -> Unit) {
    Column(Modifier.padding(horizontal = PagePadding)) {
        SectionTitle(S.artistSimilar)
        val row = rememberLazyListState()
        LazyRow(
            Modifier.dragToScroll(row).testTag("artist-similar"),
            state = row,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            items(similar, key = { it.name }) { artist ->
                val source = remember { MutableInteractionSource() }
                Column(
                    Modifier.width(128.dp).tappable(pressed = 0.97f, source = source, onClick = { onArtist(artist.name) }).testTag("similar"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Artwork(artist.picture, 128.dp, corner = 64.dp)
                    Spacer(Modifier.height(10.dp))
                    Text(artist.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        GlassScrollbar(rememberScrollbarAdapter(row), Modifier.padding(top = 6.dp), vertical = false)
    }
}

@Composable
private fun About(about: ArtistAbout) {
    var open by remember(about) { mutableStateOf(false) }
    var long by remember(about) { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = PagePadding).widthIn(max = 720.dp)) {
        SectionTitle(S.artistAbout)
        Text(
            about.text,
            style = MaterialTheme.typography.bodyLarge,
            color = Ink.Muted,
            maxLines = if (open) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) long = it.hasVisualOverflow },
            modifier = Modifier.testTag("artist-about"),
        )
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (long || open) TextLink(if (open) S.showLess else S.showMore) { open = !open }
            TextLink("Wikipedia") { openInBrowser(about.url) }
        }
    }
}

@Composable
private fun AlbumTile(album: CatalogAlbum, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Column(Modifier.width(168.dp).tappable(pressed = 0.97f, source = source, onClick = onClick).testTag("album")) {
        Artwork(if (LocalDensity.current.density > 1.5f) album.cover else album.thumb, 168.dp, corner = 12.dp)
        Spacer(Modifier.height(10.dp))
        Text(
            album.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = Ink.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(album.year.orEmpty(), style = MaterialTheme.typography.bodySmall.merge(Figures), color = Ink.Muted, maxLines = 1)
    }
}

/** An album: its songs as they are found on YouTube. */
@Composable
fun AlbumScreen(
    album: CatalogAlbum,
    artist: String,
    artists: Artists,
    playingId: String?,
    soundOn: Boolean,
    onBack: () -> Unit,
    onPlay: (Track, List<Track>) -> Unit,
    menu: @Composable ColumnScope.(Track, close: () -> Unit) -> Unit,
    bottomInset: Dp = 0.dp,
) {
    LaunchedEffect(album.id) { artists.openAlbum(album) }
    val page = artists.album(album.id) ?: AlbumPage()
    val count = when {
        page.searching -> S.artistSearching
        page.tracks.size < page.total -> S.importFound(page.tracks.size, page.total)
        else -> tracksLabel(page.tracks.size)
    }
    // While songs are being found the whole album is already listed; a click on one still being
    // looked for plays it as soon as it's there.
    val rows = remember(page) {
        if (!page.searching) page.tracks
        else page.songs.mapIndexed { i, (song, track) ->
            track ?: Track(WAITING + i, song.title, song.artists.joinToString(", "), song.durationSec, album.thumb)
        }.distinctBy { it.id }
    }
    var wanted by remember(album.id) { mutableStateOf<Int?>(null) }
    LaunchedEffect(page, wanted) {
        val i = wanted ?: return@LaunchedEffect
        val track = page.songs.getOrNull(i)?.second
        if (track != null) onPlay(track, page.tracks)
        if (track != null || !page.searching) wanted = null
    }
    CollectionScreen(
        title = album.title,
        tracks = rows,
        waiting = { it.id.startsWith(WAITING) },
        playingId = playingId,
        soundOn = soundOn,
        onBack = onBack,
        onPlay = { track, list ->
            if (track.id.startsWith(WAITING)) wanted = track.id.removePrefix(WAITING).toInt()
            else onPlay(track, list.filterNot { it.id.startsWith(WAITING) })
        },
        menu = menu,
        bottomInset = bottomInset,
        subtitle = listOfNotNull(artist, album.year, count).joinToString(" · "),
        cover = { size -> Artwork(album.cover, size, corner = 16.dp) },
        emptyNote = if (page.searching) "" else S.nothingFound,
    )
}

/** The id of a row whose song is still being looked for: this and its place in the album. */
private const val WAITING = "waiting:"
