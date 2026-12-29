package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.auth.signOutUser
import com.example.data.LocalPreferencesStore
import com.example.data.LocalReaderPrefs
import com.example.data.ReaderRepository
import com.example.i18n.AppLanguage
import com.example.pdf.PdfStorageManager
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.ReaderScreen
import com.example.ui.theme.PataReaderTheme
import com.example.ui.viewmodel.LibraryViewModel
import com.example.ui.viewmodel.ReaderViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val pendingExternalPdfUri = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        capturePdfIntent(intent)

        setContent {
            PataReaderApp(
                incomingPdfUri = pendingExternalPdfUri.value,
                onConsumeIncomingPdf = { pendingExternalPdfUri.value = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        capturePdfIntent(intent)
    }

    private fun capturePdfIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { pendingExternalPdfUri.value = it }
        }
    }
}

@Composable
fun PataReaderApp(
    incomingPdfUri: Uri?,
    onConsumeIncomingPdf: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localPrefsStore = remember(context) { LocalPreferencesStore(context.applicationContext) }
    val localPrefs by localPrefsStore.prefsFlow.collectAsStateWithLifecycle(initialValue = LocalReaderPrefs())

    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    PataReaderTheme(
        darkTheme = localPrefs.readingTheme.isDark,
        language = localPrefs.language
    ) {
        val signedInUser = currentUser
        if (signedInUser == null) {
            AuthScreen(
                language = localPrefs.language,
                onToggleLanguage = {
                    val next = if (localPrefs.language == AppLanguage.EN) AppLanguage.BN else AppLanguage.EN
                    scope.launch { localPrefsStore.saveLanguage(next) }
                },
                onAuthSuccess = {
                    currentUser = Firebase.auth.currentUser
                }
            )
        } else {
            val uid = signedInUser.uid
            key(uid) {
                AuthenticatedReaderHost(
                    currentUserId = uid,
                    userDisplayName = signedInUser.displayName ?: signedInUser.email,
                    incomingPdfUri = incomingPdfUri,
                    onConsumeIncomingPdf = onConsumeIncomingPdf,
                    onSignedOut = { currentUser = null }
                )
            }
        }
    }
}

@Composable
private fun AuthenticatedReaderHost(
    currentUserId: String,
    userDisplayName: String?,
    incomingPdfUri: Uri?,
    onConsumeIncomingPdf: () -> Unit,
    onSignedOut: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val libraryViewModel: LibraryViewModel = viewModel(
        key = "library_$currentUserId",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                LibraryViewModel(
                    repository = ReaderRepository(db),
                    localPrefs = LocalPreferencesStore(app),
                    pdfManager = PdfStorageManager(app),
                    currentUserId = currentUserId
                )
            }
        }
    )

    val prefs by libraryViewModel.localPrefsState.collectAsStateWithLifecycle()
    val activeBook by libraryViewModel.activeBook.collectAsStateWithLifecycle()
    var initialJumpPage by remember { mutableStateOf<Int?>(null) }

    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            initialJumpPage = null
            libraryViewModel.importPdf(uri)
        }
    }

    LaunchedEffect(incomingPdfUri) {
        if (incomingPdfUri != null) {
            initialJumpPage = null
            libraryViewModel.importPdf(incomingPdfUri)
            onConsumeIncomingPdf()
        }
    }

    val currentBook = activeBook
    if (currentBook == null) {
        LibraryScreen(
            viewModel = libraryViewModel,
            userDisplayName = userDisplayName,
            onPickPdf = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
            onOpenBook = { book, jumpPage ->
                initialJumpPage = jumpPage
                libraryViewModel.openBook(book)
            },
            onSignOut = {
                signOutUser(
                    credentialManager = credentialManager,
                    scope = scope,
                    onSignOutComplete = onSignedOut
                )
            }
        )
    } else {
        key("${currentUserId}_${currentBook.id}") {
            val bookToOpen = remember(currentBook, initialJumpPage) {
                val jump = initialJumpPage
                if (jump != null) {
                    currentBook.copy(currentPage = jump.toLong().coerceIn(0L, (currentBook.totalPages - 1L).coerceAtLeast(0L)))
                } else {
                    currentBook
                }
            }
            val readerViewModel: ReaderViewModel = viewModel(
                key = "reader_${currentUserId}_${currentBook.id}",
                factory = viewModelFactory {
                    initializer {
                        val app = checkNotNull(this[APPLICATION_KEY]) {
                            "APPLICATION_KEY missing from CreationExtras"
                        }
                        val databaseId = app.getString(R.string.firestore_database_id)
                        val db = FirebaseFirestore.getInstance(databaseId)
                        ReaderViewModel(
                            repository = ReaderRepository(db),
                            pdfManager = PdfStorageManager(app),
                            currentUserId = currentUserId,
                            initialBook = bookToOpen
                        )
                    }
                }
            )

            LaunchedEffect(initialJumpPage) {
                val jump = initialJumpPage
                if (jump != null) {
                    readerViewModel.goToPage(jump)
                    initialJumpPage = null
                }
            }

            val relinkLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri: Uri? ->
                if (uri != null) {
                    readerViewModel.relinkPdf(uri)
                }
            }

            ReaderScreen(
                viewModel = readerViewModel,
                prefs = prefs,
                onSelectTheme = libraryViewModel::setReadingTheme,
                onSelectFlipStyle = libraryViewModel::setPageFlipStyle,
                onBrightnessChange = libraryViewModel::setBrightness,
                onKeepScreenOnChange = libraryViewModel::setKeepScreenOn,
                onSelectLanguage = libraryViewModel::setLanguage,
                onRelinkPdf = { relinkLauncher.launch(arrayOf("application/pdf")) },
                onBack = { libraryViewModel.closeReader() }
            )
        }
    }
}
