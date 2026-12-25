package app.ehviewer.nativeclient
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.fillMaxHeight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import org.json.JSONObject
@Composable
internal fun AlbumOverview(g:JSONObject,api:Api,authors:List<GalleryTag>,saved:Int?,favorite:Boolean,siteFavorite:Boolean,canRead:Boolean,
    localActionsEnabled:Boolean, read:(Int, Boolean)->Unit, search:(String)->Unit, remote:()->Unit, toggle:()->Unit, download:()->Unit) {
    val colors=MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom=6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                        BookCover(g.str("cover"), api, format = CoverFormat.Detail)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                val titleStyle = MaterialTheme.typography.headlineSmall
                                Text(
                                    g.str("title"), Modifier.weight(1f),
                                    style = titleStyle.copy(fontSize = 16.sp,
                                        lineHeight = 21.sp),
                                    fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )

                            }
                            if(authors.isNotEmpty()) AlbumSearchTerms(authors,"、",MaterialTheme.typography.bodyMedium,true,1){search(it)}
                            val posted = g.str("Posted")
                            if (posted.isNotBlank()) Text("发布 $posted", fontSize = 12.sp, color = colors.onSurfaceVariant)
                            val uploader = g.str("uploader")
                            if (uploader.isNotBlank()) Text(uploader, Modifier.clickable { search("uploader:$uploader") },
                                fontSize = 12.sp, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Row(Modifier.height(32.dp).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    for(key in listOf("category","rating","Length","Language","File Size","Favorited"))
                        if(g.str(key).isNotBlank()) Text(g.str(key),fontSize=12.sp,color=colors.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically){
                    val actionColors=LocalActionIconColors.current
                    AlbumActionIcon(JasmineGlyph.ReadBeginning,"从零开始",canRead,actionColors.read){read(0, false)}
                    AlbumActionIcon(JasmineGlyph.Play,"继续阅读",saved!=null,actionColors.continueRead){saved?.let { read(it, true) }}
                    Spacer(Modifier.weight(1f))
                    AlbumActionIcon(JasmineGlyph.FolderMove,
                        if (siteFavorite) "已加入站点收藏，管理收藏目录" else "站点收藏", api.session.isNotEmpty(),
                        if (siteFavorite) actionColors.moveFavorite else colors.onSurfaceVariant, onClick = remote)
                    AlbumActionIcon(if(favorite) JasmineGlyph.StarFilled else JasmineGlyph.Star,
                        if(favorite)"取消收藏" else "收藏",localActionsEnabled,
                        if(favorite)LocalJasmineColors.current.status.starred else colors.onSurfaceVariant,onClick=toggle)
                    AlbumDownloadIcon(JasmineGlyph.Download,"下载本书",canRead && localActionsEnabled,iconSize=24.dp,onClick=download)
                }
    }
}
@Composable
private fun AlbumSearchTerms(
    terms: List<GalleryTag>, separator: String, style: TextStyle, enabled: Boolean,
    maxLines: Int = Int.MAX_VALUE, overflowed: (Boolean) -> Unit = {}, onSearch: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val link = TextLinkStyles(style = SpanStyle(color = colors.primary),
        pressedStyle = SpanStyle(color = colors.onPrimaryContainer, background = colors.primaryContainer))
    val text = buildAnnotatedString {
        terms.forEachIndexed { index, term ->
            if (index > 0) append(separator)
            if (enabled && term.raw.isNotBlank()) {
                withLink(LinkAnnotation.Clickable(term.raw, link, linkInteractionListener = { onSearch(term.raw) })) { append(term.label) }
            } else append(term.label)
        }
    }
    Text(text, color = colors.onSurfaceVariant, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        onTextLayout = { overflowed(it.hasVisualOverflow) })
}

@Composable
private fun AlbumDownloadIcon(icon: JasmineGlyph, description: String, enabled: Boolean, count: Int = 0,
    iconSize: androidx.compose.ui.unit.Dp = 20.dp, onClick: () -> Unit) {
    val colors = LocalActionIconColors.current
    AlbumActionIcon(icon, description, enabled,
        if (icon == JasmineGlyph.DownloadBatch) colors.downloadBatch else colors.download,
        count = count, iconSize = iconSize, onClick = onClick)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumActionIcon(
    icon: JasmineGlyph, description: String, enabled: Boolean, tint: Color,
    waiting: Boolean = false, count: Int = 0, iconSize: androidx.compose.ui.unit.Dp = 24.dp, onClick: () -> Unit,
) {
    val label = if (count > 0) "$description，已选 $count 话" else description
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, enabled = enabled,
            modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
            if (waiting && loadingHasWaited(150)) {
                JasmineLoadingDots("正在$description")
            } else {
                BadgedBox(badge = { if (count > 0) Badge { Text(count.toString()) } }) {
                    JasmineIcon(icon, Modifier.size(iconSize),
                        color = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                }
            }
        }
    }
}
