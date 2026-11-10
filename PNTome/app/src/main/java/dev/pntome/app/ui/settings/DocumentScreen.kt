package dev.pntome.app.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Stateful entry for a Settings document: reads it from the APK assets off the main thread
 * (the license is ~20 KB) and renders it with [DocumentContent].
 */
@Composable
fun DocumentScreen(
    doc: AppDocument,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var blocks by remember(doc) { mutableStateOf<List<DocBlock>?>(null) }
    LaunchedEffect(doc) {
        blocks = withContext(Dispatchers.IO) {
            val body = DocumentText.load(doc) { name -> readAsset(context, name) }
            if (doc == AppDocument.ABOUT) listOf(versionBlock(context)) + body else body
        }
    }
    DocumentContent(title = doc.title, blocks = blocks, onBack = onBack, modifier = modifier)
}

/** Stateless document UI; [blocks] null while loading. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentContent(
    title: String,
    blocks: List<DocBlock>?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { innerPadding ->
        if (blocks == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
            return@Scaffold
        }
        // Selectable so a user can copy e.g. a license paragraph or a help step.
        SelectionContainer {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 20.dp,
                    vertical = 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(blocks) { block -> Block(block) }
            }
        }
    }
}

@Composable
private fun Block(block: DocBlock) {
    when (block) {
        is DocBlock.Heading -> Text(
            text = block.text,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 8.dp)
                .semantics { heading() },
        )
        is DocBlock.Paragraph -> Text(block.text, style = MaterialTheme.typography.bodyMedium)
        is DocBlock.Bullet -> Row(modifier = Modifier.fillMaxWidth()) {
            Text("•  ", style = MaterialTheme.typography.bodyMedium)
            Text(block.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
    }
}

private fun readAsset(context: Context, name: String): String? = try {
    context.assets.open(name).bufferedReader().use { it.readText() }
} catch (e: IOException) {
    null
}

/** "Version 0.1.0 (10099)" from the installed package, shown at the top of About. */
private fun versionBlock(context: Context): DocBlock {
    val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    val name = info?.versionName ?: "unknown"
    @Suppress("DEPRECATION")
    val code = info?.let {
        if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong()
    }
    return DocBlock.Paragraph(if (code != null) "Version $name ($code)" else "Version $name")
}
