/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.screens

import com.convx.music.ui.utils.plusStart
import com.convx.music.ui.utils.bleedStart
import com.convx.music.ui.component.sf
import com.convx.music.ui.component.SymbolIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Size as CoilSize
import com.composables.sfsymbols.SfSymbols
import com.composables.sfsymbols.monochrome.SFMusicNote
import com.composables.sfsymbols.monochrome.SFXmark
import com.convx.music.R
import com.convx.music.models.MediaMetadata
import com.convx.music.ui.component.ArtworkBlurMesh
import com.convx.music.ui.component.BlurredBackdropImage
import com.convx.music.ui.component.LocalItemPrefs
import com.convx.music.ui.component.NavigationTitle
import com.convx.music.ui.component.YouTubeGridItem
import com.convx.music.ui.component.flipAndMultiply
import com.convx.music.ui.component.homeCardRim
import com.convx.music.ui.component.shapes.ContinuousRoundedRectangle
import com.convx.music.ui.component.thumbnailPx
import com.convx.music.ui.ios.compat.AppTheme
import com.convx.music.ui.ios.compat.Icon
import com.convx.music.ui.ios.compat.Text
import com.convx.music.ui.ios.foundation.IosTheme
import com.convx.music.ui.screens.library.apple.Cover
import com.convx.music.ui.theme.AppPage
import com.convx.music.ui.theme.LocalPageMetrics
import com.convx.music.ui.theme.rememberArtworkTint
import com.convx.music.ui.utils.rememberArtworkSourceOwner
import com.convx.music.ui.utils.rememberGridSpacing
import com.convx.music.ui.utils.resizeHighResArtworkUrl
import com.convx.music.ui.utils.sharedArtworkImageListener
import com.convx.music.ui.utils.sharedArtworkSource
import com.music.innertube.models.AlbumItem
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.PlaylistItem
import com.music.innertube.models.SongItem
import com.music.innertube.models.YTItem

/** Builds the home feed with its header and music recommendation rails. */
internal fun LazyListScope.figmaHomeContent(
    deps: HomeSectionDeps,
    mediaMetadata: State<MediaMetadata?>,
    isPlaying: State<Boolean>,
    topPicks: List<YTItem>,
    topPicksTitle: String,
    newReleaseAlbums: List<AlbumItem>,
    newReleaseTitle: String,
    trending: List<YTItem>,
    trendingTitle: String,
) {
    figmaRail(
        deps = deps,
        mediaMetadata = mediaMetadata,
        isPlaying = isPlaying,
        key = "top_picks",
        title = topPicksTitle,
        route = "charts_screen",
        items = topPicks,
        hero = true,
    )
    figmaRail(
        deps = deps,
        mediaMetadata = mediaMetadata,
        isPlaying = isPlaying,
        key = "new_albums",
        title = newReleaseTitle,
        route = "new_release",
        items = newReleaseAlbums,
    )
    figmaRail(
        deps = deps,
        mediaMetadata = mediaMetadata,
        isPlaying = isPlaying,
        key = "trending",
        title = trendingTitle,
        route = "charts_screen",
        items = trending,
    )
}

/** Adds a titled horizontal rail; Top Picks can use the larger hero layout. */
internal fun LazyListScope.figmaRail(
    deps: HomeSectionDeps,
    mediaMetadata: State<MediaMetadata?>,
    isPlaying: State<Boolean>,
    key: String,
    title: String,
    route: String,
    items: List<YTItem>,
    hero: Boolean = false,
) {
    if (items.isEmpty()) return
    if (!hero && items.isSongShelf()) {
        item(key = "${key}_title", contentType = "section_title") {
            NavigationTitle(
                title = title,
                modifier = Modifier.animateItem(),
                onClick = { deps.navController.navigate(route) },
            )
        }
        shelfList(key = "${key}_list", deps = deps, entries = items.distinctBy { it.id }.map { it.toShelfEntry(deps) })
        return
    }
    if (!hero) {
        item(key = "${key}_title", contentType = "section_title") {
            NavigationTitle(
                title = title,
                modifier = Modifier.animateItem(),
                onClick = { deps.navController.navigate(route) },
            )
        }
    }
    item(key = "${key}_list", contentType = if (hero) "hero_rail" else "rail") {
        // Compensate for tile padding so covers keep their intended size, gap, and edge inset.
        val gs = rememberGridSpacing()
        val prefs = LocalItemPrefs.current
        val railState = rememberLazyListState()
        Column(Modifier.animateItem()) {
        if (hero) {
            // Keep the hero title flush to the 20dp page gutter and close to the cards.
            CompositionLocalProvider(
                LocalPageMetrics provides LocalPageMetrics.current.copy(gutter = AppPage.Gutter, headerTop = 0.dp, headerBottom = 4.dp),
            ) {
                NavigationTitle(
                    title = title,
                    onClick = { deps.navController.navigate(route) },
                )
            }
        }
        // Add the tile's horizontal padding to keep the cover itself 154.dp wide.
        CompositionLocalProvider(LocalItemPrefs provides prefs.copy(gridCardHeightOverrideDp = (154.dp + gs).value.toInt())) {
            LazyRow(
                state = railState,
                contentPadding = PaddingValues(
                    horizontal = if (hero) AppPage.Gutter else (AppPage.Gutter - gs / 2).coerceAtLeast(0.dp),
                ).plusStart(deps.sideInset),
                horizontalArrangement = Arrangement.spacedBy(if (hero) AppPage.HeroCardGap else (AppPage.HeroCardGap - gs).coerceAtLeast(0.dp)),
                modifier = Modifier.fillMaxWidth().bleedStart(deps.sideInset),
            ) {
                items(items, key = { it.id }, contentType = { if (hero) "figma_hero" else "figma_card" }) { item ->
                    HomePopMenu(
                        pop = HomePop.Yt(item),
                        deps = deps,
                        thumbnailUrl = item.thumbnail,
                        title = item.title,
                        subtitle = item.shelfSubtitle(),
                        onClick = { deps.openYtItem(item) },
                        modifier = Modifier.animateItem(),
                    ) {
                        if (hero) {
                            FigmaTopPickCard(
                                item = item,
                                highResolutionArtwork = key == "top_picks",
                            )
                        } else {
                            YouTubeGridItem(
                                item = item,
                                isActive = item.id == mediaMetadata.value?.id,
                                isPlaying = isPlaying.value && item.id == mediaMetadata.value?.id,
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

/**
 * Apple Music Home's "Transfer music" card: 16dp from the edges, 20dp continuous
 * corners on secondarySystemBackground, red glyph + 15sp body, a 24dp grey close
 * disc top-right and a full-width tinted "Get Started" capsule underneath.
 */
@Composable
internal fun HomeSignInCard(onGetStarted: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = IosTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AppPage.Gutter)
            .clip(ContinuousRoundedRectangle(20.dp))
            .background(colors.secondarySystemBackground)
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            SymbolIcon(symbol = sf("SFMusicNote"), contentDescription = null, size = 44.dp, modifier = Modifier.padding(top = 8.dp).padding(6.dp), tint = colors.systemRed)
            Text(
                text = stringResource(R.string.home_sign_in_card_body),
                fontSize = 15.sp,
                lineHeight = 20.sp,
                letterSpacing = (-0.23).sp,
                fontWeight = FontWeight.Medium,
                color = colors.label,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp, top = 8.dp, end = 8.dp),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(colors.tertiarySystemFill)
                    .clickable(onClick = onDismiss),
            ) {
                SymbolIcon(symbol = sf("SFXmark"), contentDescription = stringResource(R.string.dismiss), size = 10.dp, tint = colors.secondaryLabel)
            }
        }
        Spacer(Modifier.height(14.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(end = 4.dp)
                .fillMaxWidth()
                .height(44.dp)
                .clip(ContinuousRoundedRectangle(12.dp))
                .background(colors.accent.copy(alpha = 0.12f))
                .clickable(onClick = onGetStarted),
        ) {
            Text(
                text = stringResource(R.string.get_started),
                fontSize = 15.sp,
                letterSpacing = (-0.23).sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.accent,
            )
        }
    }
}

/**
 * Top Picks card with artwork reflected in a frosted footer and centered overlay text.
 */
@Composable
internal fun FigmaTopPickCard(
    item: YTItem,
    modifier: Modifier = Modifier,
    highResolutionArtwork: Boolean = true,
) {
    FigmaTopPickCard(
        thumbnail = item.thumbnail,
        title = item.title,
        label = when (item) {
            is SongItem -> item.artists.firstOrNull()?.name
            is AlbumItem -> item.artists?.firstOrNull()?.name
            is PlaylistItem -> item.author?.name
            is ArtistItem -> null
        },
        detail = when (item) {
            is AlbumItem -> item.year?.toString()
            is SongItem -> item.album?.name
            else -> null
        },
        // A song opens its album, so it claims the album's id for the cover flight.
        artworkKey = if (item is SongItem) item.album?.id else item.id,
        modifier = modifier,
        highResolutionArtwork = highResolutionArtwork,
    )
}

@Composable
internal fun FigmaTopPickCard(
    thumbnail: String?,
    title: String,
    label: String?,
    detail: String?,
    artworkKey: String?,
    modifier: Modifier = Modifier,
    highResolutionArtwork: Boolean = true,
) {
    val shape = ContinuousRoundedRectangle(20.dp)
    val context = LocalContext.current
    val decodePx = if (highResolutionArtwork) maxOf(thumbnailPx(242.dp), 720) else 0
    val resolvedThumbnail = remember(thumbnail, highResolutionArtwork, decodePx) {
        if (highResolutionArtwork) resizeHighResArtworkUrl(thumbnail, maxOf(decodePx, 1000)) else thumbnail
    }
    val tints = rememberArtworkTint(resolvedThumbnail)
    val cardColor = remember(tints) {
        lerp(tints.firstOrNull() ?: Color.Black, Color.Black, 0.48f)
    }
    val artworkOwner = rememberArtworkSourceOwner()
    val imageListener = sharedArtworkImageListener(artworkOwner, resolvedThumbnail)
    val request = remember(resolvedThumbnail, highResolutionArtwork, decodePx) {
        ImageRequest.Builder(context)
            .data(resolvedThumbnail)
            .apply {
                if (highResolutionArtwork) {
                    resolvedThumbnail?.let(::diskCacheKey)
                    size(CoilSize(decodePx, decodePx))
                    allowHardware(true)
                }
            }
            .crossfade(false)
            .build()
    }
    var wideArt by remember(resolvedThumbnail) { mutableStateOf(false) }
    val projectedBlur = 24f * (LocalConfiguration.current.screenWidthDp / 242f)

    Column(modifier = modifier.width(242.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .height(323.dp)
                .fillMaxWidth()
                .shadow(
                    elevation = 20.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = 0.16f),
                    spotColor = Color.Black.copy(alpha = 0.16f),
                )
                .clip(shape)
                .background(cardColor)
                .homeCardRim(shape),
        ) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .size(242.dp),
            ) {
                if (wideArt) {
                    BlurredBackdropImage(
                        model = resolvedThumbnail,
                        screenBlurRadiusDp = projectedBlur,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                AsyncImage(
                    model = request,
                    onSuccess = { state ->
                        val image = state.result.image
                        wideArt = image.width > image.height * 1.15f
                        imageListener.invoke(state)
                    },
                    contentDescription = null,
                    contentScale = if (wideArt) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier
                        .sharedArtworkSource(artworkKey, resolvedThumbnail, artworkOwner)
                        .matchParentSize(),
                )
            }
            // Feathered frosted footer: overlaps the cover's lower edge smoothly with no hard seam.
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(112.dp),
            ) {
                Box(
                    Modifier
                        .matchParentSize()
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    0.28f to Color.Black,
                                    1.0f to Color.Black,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                ) {
                    ArtworkBlurMesh(
                        model = resolvedThumbnail,
                        modifier = Modifier.matchParentSize(),
                        finish = { bitmap -> flipAndMultiply(bitmap, android.graphics.Color.rgb(0xC7, 0xC7, 0xC7)) },
                        finishKey = "topPickFrost",
                    )
                    Box(
                        Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    0.38f to Color.Black.copy(alpha = 0.22f),
                                    1.0f to Color.Black.copy(alpha = 0.44f),
                                ),
                            ),
                    )
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(81.dp)
                        .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.Top,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = title,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        letterSpacing = (-0.23).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    if (!label.isNullOrBlank()) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            letterSpacing = (-0.08).sp,
                            color = Color.White.copy(alpha = 0.9f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (!detail.isNullOrBlank()) {
                        Text(
                            text = detail,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            letterSpacing = (-0.08).sp,
                            color = Color.White.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
