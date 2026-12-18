package com.hawkyss.uniplayerplus.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hawkyss.uniplayerplus.core.GameIconExtractor
import com.hawkyss.uniplayerplus.core.GameItem
import com.hawkyss.uniplayerplus.core.GameRepository
import kotlinx.coroutines.launch

private enum class GameSortOrder(val label: String) {
    NAME_ASC("Nombre (A-Z)"),
    NAME_DESC("Nombre (Z-A)"),
    RECENT("Recientes")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onNavigateToSettings: (String?) -> Unit,
    onNavigateToRuntimes: () -> Unit,
    onLaunchGame: (String) -> Unit
) {
    val context = LocalContext.current
    val repository = remember(context) { GameRepository(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun showMessage(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    var games by remember { mutableStateOf(repository.loadGames()) }
    var isGridView by remember { mutableStateOf(true) }

    // Extraer automáticamente íconos faltantes para juegos con ruta real
    LaunchedEffect(games.size) {
        val candidates = games.filter {
            it.iconUri.isNullOrBlank() &&
                it.executablePath.isNotBlank() &&
                !it.executablePath.startsWith("content://")
        }
        if (candidates.isEmpty()) return@LaunchedEffect

        var changed = false
        val updated = games.map { game ->
            if (game.iconUri.isNullOrBlank() &&
                game.executablePath.isNotBlank() &&
                !game.executablePath.startsWith("content://")
            ) {
                val extracted = GameIconExtractor.extractAndSaveIcon(
                    context = context,
                    executablePath = game.executablePath,
                    folderPath = game.folderPath
                )
                if (extracted != null) {
                    changed = true
                    game.copy(iconUri = extracted)
                } else {
                    game
                }
            } else {
                game
            }
        }
        if (changed) {
            repository.saveGames(updated)
            games = updated
        }
    }
    var sortOrder by remember { mutableStateOf(GameSortOrder.NAME_ASC) }

    var sortMenuExpanded by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var gameToEdit by remember { mutableStateOf<GameItem?>(null) }
    var showRemoveMissingDialog by remember { mutableStateOf(false) }
    var contextMenuGameId by remember { mutableStateOf<String?>(null) }

    val sortedGames = remember(games, sortOrder) {
        when (sortOrder) {
            GameSortOrder.NAME_ASC -> games.sortedBy { it.title.lowercase() }
            GameSortOrder.NAME_DESC -> games.sortedByDescending { it.title.lowercase() }
            GameSortOrder.RECENT -> games.sortedWith(
                compareByDescending<GameItem> { it.lastPlayed ?: Long.MIN_VALUE }
                    .thenBy { it.title.lowercase() }
            )
        }
    }

    val menuOptions = remember {
        listOf(
            "Configuración",
            "Copia de seguridad / Restauración",
            "Eliminar juegos faltantes",
            "Catálogo / Guías",
            "Complementos (Runtimes)",
            "Ayuda",
            "Información"
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "UniPlayer+",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurface
                ),
                actions = {
                    // 1) Agregar juego (+)
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "Agregar juego"
                        )
                    }

                    // 2) Filtrar / Ordenar
                    Box {
                        IconButton(onClick = { sortMenuExpanded = true }) {
                            Icon(
                                imageVector = Icons.Rounded.FilterList,
                                contentDescription = "Filtrar / Ordenar"
                            )
                        }
                        DropdownMenu(
                            expanded = sortMenuExpanded,
                            onDismissRequest = { sortMenuExpanded = false },
                            modifier = Modifier.background(MaterialTheme.colorScheme.surface)
                        ) {
                            GameSortOrder.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = option.label,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    },
                                    trailingIcon = if (sortOrder == option) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        sortOrder = option
                                        sortMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    // 3) Cambiar vista (cuadrícula / lista)
                    IconButton(onClick = { isGridView = !isGridView }) {
                        Icon(
                            imageVector = if (isGridView) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                            contentDescription = if (isGridView) "Cambiar a vista de lista" else "Cambiar a cuadrícula"
                        )
                    }

                    // 4) Menú de tres puntos (⋮)
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "Más opciones"
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            modifier = Modifier.background(MaterialTheme.colorScheme.surface)
                        ) {
                            menuOptions.forEach { label ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = label,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        when (label) {
                                            "Configuración" -> onNavigateToSettings(null)
                                            "Eliminar juegos faltantes" -> showRemoveMissingDialog = true
                                            "Complementos (Runtimes)" -> onNavigateToRuntimes()
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    val intent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://paypal.me/wakyssgod")
                    )
                    runCatching { context.startActivity(intent) }.onFailure {
                        showMessage("No se pudo abrir PayPal")
                    }
                },
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                },
                text = {
                    Text(
                        text = "Donar · PayPal",
                        style = MaterialTheme.typography.labelLarge
                    )
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(50)
            )
        }
    ) { innerPadding ->
        if (sortedGames.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No hay juegos en la biblioteca.\nPulsa + para agregar uno.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        } else if (isGridView) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 88.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(sortedGames, key = { it.id }) { game ->
                    GameGridCard(
                        game = game,
                        menuExpanded = contextMenuGameId == game.id,
                        onDismissMenu = { contextMenuGameId = null },
                        onClick = { onLaunchGame(game.id) },
                        onLongClick = { contextMenuGameId = game.id },
                        onEdit = {
                            contextMenuGameId = null
                            gameToEdit = game
                        },
                        onGameSettings = {
                            contextMenuGameId = null
                            onNavigateToSettings(game.id)
                        },
                        onDelete = {
                            contextMenuGameId = null
                            games = repository.deleteGame(game.id)
                            showMessage("\"${game.title}\" eliminado")
                        }
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(sortedGames, key = { it.id }) { game ->
                    GameListRow(
                        game = game,
                        menuExpanded = contextMenuGameId == game.id,
                        onDismissMenu = { contextMenuGameId = null },
                        onClick = { onLaunchGame(game.id) },
                        onLongClick = { contextMenuGameId = game.id },
                        onEdit = {
                            contextMenuGameId = null
                            gameToEdit = game
                        },
                        onGameSettings = {
                            contextMenuGameId = null
                            onNavigateToSettings(game.id)
                        },
                        onDelete = {
                            contextMenuGameId = null
                            games = repository.deleteGame(game.id)
                            showMessage("\"${game.title}\" eliminado")
                        }
                    )
                }
            }
        }
    }

    // Diálogo para agregar juego
    if (showAddDialog) {
        AddGameDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { newGame ->
                games = repository.addGame(newGame)
                showAddDialog = false
                showMessage("\"${newGame.title}\" agregado")
            }
        )
    }

    // Diálogo para editar juego
    gameToEdit?.let { editing ->
        AddGameDialog(
            initialGame = editing,
            onDismiss = { gameToEdit = null },
            onConfirm = { updatedGame ->
                games = repository.updateGame(updatedGame)
                gameToEdit = null
                showMessage("\"${updatedGame.title}\" actualizado")
            }
        )
    }

    // Confirmación para eliminar juegos faltantes
    if (showRemoveMissingDialog) {
        AlertDialog(
            onDismissRequest = { showRemoveMissingDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text("Eliminar juegos faltantes") },
            text = {
                Text("Se eliminarán de la biblioteca las entradas cuyo archivo ejecutable no exista o no sea accesible.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val (updated, removedCount) = repository.removeMissingGames()
                        games = updated
                        showRemoveMissingDialog = false
                        val message = when (removedCount) {
                            0 -> "No se encontraron juegos faltantes"
                            1 -> "Se eliminó 1 juego faltante"
                            else -> "Se eliminaron $removedCount juegos faltantes"
                        }
                        showMessage(message)
                    }
                ) {
                    Text(
                        text = "Eliminar",
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveMissingDialog = false }) {
                    Text(
                        text = "Cancelar",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GameGridCard(
    game: GameItem,
    menuExpanded: Boolean,
    onDismissMenu: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onEdit: () -> Unit,
    onGameSettings: () -> Unit,
    onDelete: () -> Unit
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick
                )
                .padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            GameIconView(
                iconUri = game.iconUri,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = game.title,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = MaterialTheme.colorScheme.onBackground
                ),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        }

        GameContextMenu(
            expanded = menuExpanded,
            onDismiss = onDismissMenu,
            onEdit = onEdit,
            onGameSettings = onGameSettings,
            onDelete = onDelete
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GameListRow(
    game: GameItem,
    menuExpanded: Boolean,
    onDismissMenu: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onEdit: () -> Unit,
    onGameSettings: () -> Unit,
    onDelete: () -> Unit
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surface)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick
                )
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GameIconView(
                iconUri = game.iconUri,
                modifier = Modifier.size(56.dp),
                placeholderIconSize = 24.dp
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = game.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = game.engineType,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        GameContextMenu(
            expanded = menuExpanded,
            onDismiss = onDismissMenu,
            onEdit = onEdit,
            onGameSettings = onGameSettings,
            onDelete = onDelete
        )
    }
}

@Composable
private fun GameContextMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onGameSettings: () -> Unit,
    onDelete: () -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.background(MaterialTheme.colorScheme.surface)
    ) {
        DropdownMenuItem(
            text = {
                Text(
                    text = "Editar",
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            onClick = onEdit
        )
        DropdownMenuItem(
            text = {
                Text(
                    text = "Configuración del juego",
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            onClick = onGameSettings
        )
        DropdownMenuItem(
            text = {
                Text(
                    text = "Eliminar",
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            onClick = onDelete
        )
    }
}
