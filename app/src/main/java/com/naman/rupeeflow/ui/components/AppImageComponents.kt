package com.naman.rupeeflow.ui.components

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.naman.rupeeflow.RupeeFlowApplication
import com.naman.rupeeflow.attachment.AttachmentOperationState
import com.naman.rupeeflow.attachment.PendingAttachmentManager
import com.naman.rupeeflow.data.local.ImageStorageManager
import com.naman.rupeeflow.domain.model.Friend
import com.naman.rupeeflow.domain.model.FriendGroup
import com.naman.rupeeflow.security.AppLockState
import com.naman.rupeeflow.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Loads an ImageBitmap from a local file path with IO dispatcher caching.
 */
@Composable
fun rememberBitmapFromPath(path: String?): ImageBitmap? {
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        if (path.isNullOrBlank()) {
            bitmap = null
            return@LaunchedEffect
        }
        bitmap = withContext(Dispatchers.IO) {
            try {
                val file = File(path)
                if (file.exists() && file.length() > 0) {
                    val opts = BitmapFactory.Options().apply {
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                    BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
                } else null
            } catch (_: Exception) {
                null
            }
        }
    }
    return bitmap
}

val DETERMINISTIC_AVATAR_PALETTE = listOf(
    Color(0xFF3B82F6), // Blue
    Color(0xFF06B6D4), // Cyan
    Color(0xFF10B981), // Emerald
    Color(0xFF8B5CF6), // Purple
    Color(0xFFEC4899), // Pink
    Color(0xFFF97316), // Orange
    Color(0xFF6366F1), // Indigo
    Color(0xFF14B8A6)  // Teal
)

fun getDeterministicColor(identifier: String): Color {
    val hash = kotlin.math.abs(identifier.hashCode())
    return DETERMINISTIC_AVATAR_PALETTE[hash % DETERMINISTIC_AVATAR_PALETTE.size]
}

/**
 * Friend Avatar displaying profile picture if present, or consistent initials fallback.
 */
@Composable
fun FriendAvatar(
    name: String,
    profileImagePath: String?,
    id: Long = 0,
    modifier: Modifier = Modifier.size(44.dp),
    fallbackColor: Color? = null
) {
    val bitmap = rememberBitmapFromPath(profileImagePath)
    val color = fallbackColor ?: getDeterministicColor(name.ifBlank { id.toString() })

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = name,
            modifier = modifier
                .clip(CircleShape)
                .border(1.dp, color.copy(alpha = 0.4f), CircleShape),
            contentScale = ContentScale.Crop
        )
    } else {
        val initials = name.split(" ")
            .mapNotNull { it.firstOrNull()?.toString() }
            .take(2)
            .joinToString("")
            .uppercase()

        Box(
            modifier = modifier
                .clip(CircleShape)
                .background(color.copy(alpha = 0.2f))
                .border(1.dp, color.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initials.ifBlank { "F" },
                style = MaterialTheme.typography.titleSmall,
                color = color,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Friend Avatar displaying profile picture if present, or initials fallback.
 */
@Composable
fun FriendAvatar(
    friend: Friend,
    modifier: Modifier = Modifier.size(44.dp),
    fallbackColor: Color? = null
) {
    FriendAvatar(
        name = friend.name,
        profileImagePath = friend.profileImagePath,
        id = friend.id,
        modifier = modifier,
        fallbackColor = fallbackColor
    )
}

/**
 * Trip Cover Avatar displaying trip cover image or styled travel icon, visually distinct from friend circles.
 */
@Composable
fun TripCoverAvatar(
    group: com.naman.rupeeflow.domain.model.ExpenseGroup,
    modifier: Modifier = Modifier.size(48.dp),
    cornerRadius: Dp = 14.dp
) {
    val bitmap = rememberBitmapFromPath(group.coverImageUri)
    val themeColor = try {
        Color(android.graphics.Color.parseColor(group.colorHex ?: "#3B82F6"))
    } catch (_: Exception) {
        getDeterministicColor(group.name)
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = group.name,
            modifier = modifier
                .clip(RoundedCornerShape(cornerRadius))
                .border(1.5.dp, themeColor.copy(alpha = 0.6f), RoundedCornerShape(cornerRadius)),
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(cornerRadius))
                .background(themeColor.copy(alpha = 0.2f))
                .border(1.5.dp, themeColor.copy(alpha = 0.5f), RoundedCornerShape(cornerRadius)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.CardTravel,
                contentDescription = group.name,
                tint = themeColor,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

/**
 * Trip Cover Banner for Trip Details Screen header dashboard.
 */
@Composable
fun TripCoverBanner(
    group: com.naman.rupeeflow.domain.model.ExpenseGroup,
    modifier: Modifier = Modifier.fillMaxWidth().height(140.dp)
) {
    val bitmap = rememberBitmapFromPath(group.coverImageUri)
    val themeColor = try {
        Color(android.graphics.Color.parseColor(group.colorHex ?: "#3B82F6"))
    } catch (_: Exception) {
        getDeterministicColor(group.name)
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = group.name,
            modifier = modifier
                .clip(RoundedCornerShape(16.dp))
                .border(1.dp, themeColor.copy(alpha = 0.4f), RoundedCornerShape(16.dp)),
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(16.dp))
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        colors = listOf(
                            themeColor.copy(alpha = 0.35f),
                            themeColor.copy(alpha = 0.15f)
                        )
                    )
                )
                .border(1.dp, themeColor.copy(alpha = 0.4f), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Default.Flight,
                    contentDescription = null,
                    tint = themeColor,
                    modifier = Modifier.size(40.dp)
                )
                if (!group.destination.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = group.destination!!,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textPrimary
                    )
                }
            }
        }
    }
}

/**
 * Group Avatar displaying group image if present, or group icon / initials.
 */
@Composable
fun GroupAvatar(
    group: FriendGroup,
    modifier: Modifier = Modifier.size(44.dp),
    fallbackColor: Color = VibrantCyan
) {
    val bitmap = rememberBitmapFromPath(group.groupImagePath)

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = group.name,
            modifier = modifier
                .clip(CircleShape)
                .border(1.dp, fallbackColor.copy(alpha = 0.4f), CircleShape),
            contentScale = ContentScale.Crop
        )
    } else {
        val initials = group.name.split(" ")
            .mapNotNull { it.firstOrNull()?.toString() }
            .take(2)
            .joinToString("")
            .uppercase()

        Box(
            modifier = modifier
                .clip(CircleShape)
                .background(fallbackColor.copy(alpha = 0.2f))
                .border(1.dp, fallbackColor.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initials.ifBlank { "G" },
                style = MaterialTheme.typography.titleSmall,
                color = fallbackColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Row of mini avatars representing group members.
 */
@Composable
fun GroupMemberAvatarRow(
    memberIds: List<Long>,
    allFriends: List<Friend>,
    modifier: Modifier = Modifier,
    avatarSize: Dp = 22.dp,
    maxAvatars: Int = 3
) {
    val isDark = AppTheme.isDark
    val members = remember(memberIds, allFriends) {
        memberIds.mapNotNull { mId -> allFriends.firstOrNull { it.id == mId } }
    }
    if (members.isEmpty()) return

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy((-6).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        members.take(maxAvatars).forEach { member ->
            FriendAvatar(
                friend = member,
                modifier = Modifier
                    .size(avatarSize)
                    .border(1.dp, if (isDark) CharcoalCard else AppTheme.colors.surface, CircleShape)
            )
        }
        if (members.size > maxAvatars) {
            Box(
                modifier = Modifier
                    .size(avatarSize)
                    .clip(CircleShape)
                    .background(if (isDark) CharcoalCardHover else Color(0xFFF1F5F9))
                    .border(1.dp, if (isDark) GlassBorder else AppTheme.colors.cardBorder, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "+${members.size - maxAvatars}",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 9.sp,
                    color = AppTheme.colors.textSecondary,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

// ✅ Reusable Bill / Receipt attachment component supporting both Image and PDF documents
@Composable
fun BillAttachmentSection(
    billImagePath: String?,
    onImageSelected: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = AppTheme.isDark
    val context = LocalContext.current
    var showFullscreenReceipt by remember { mutableStateOf(false) }

    val pendingAttachmentManager = remember { PendingAttachmentManager.getInstance(context) }
    val attachmentState by pendingAttachmentManager.state.collectAsState()
    val errorMessage by pendingAttachmentManager.errorMessage.collectAsState()
    val appLockManager = remember {
        (context.applicationContext as? RupeeFlowApplication)?.appContainer?.appLockManager
    }

    // ✅ Deliver ready attachment to caller once finalized
    LaunchedEffect(attachmentState) {
        if (attachmentState == AttachmentOperationState.ATTACHMENT_READY) {
            val readyPath = pendingAttachmentManager.consumeReadyAttachment()
            if (readyPath != null) {
                onImageSelected(readyPath)
            }
        }
    }

    // ✅ Storage Access Framework document picker supporting images and PDFs
    val documentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val isLocked = appLockManager?.lockState?.value == AppLockState.LOCKED
        pendingAttachmentManager.onPickerResult(context, uri, isLocked)
    }

    // ✅ Full-resolution camera capture with pre-created FileProvider URI
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        val isLocked = appLockManager?.lockState?.value == AppLockState.LOCKED
        pendingAttachmentManager.onCameraResult(context, success, isLocked)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.ReceiptLong,
                    contentDescription = null,
                    tint = AppTheme.colors.primaryAccent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Receipt / Bill Attachment (Image or PDF)",
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.colors.textSecondary
                )
            }
            if (billImagePath != null) {
                TextButton(
                    onClick = {
                        ImageStorageManager.deleteImage(billImagePath)
                        pendingAttachmentManager.cancelOperation()
                        onImageSelected(null)
                    },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("Remove", color = if (isDark) CoralRed else Color(0xFFDC2626), style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        // ✅ Show processing indicator while attachment is being saved/compressed
        if (attachmentState == AttachmentOperationState.PROCESSING_ATTACHMENT) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isDark) CharcoalCard else AppTheme.colors.surface,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (isDark) GlassBorder else AppTheme.colors.cardBorder
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = AppTheme.colors.primaryAccent
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Processing bill attachment...",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )
                }
            }
        }

        // ✅ Show error message if attachment failed
        if (!errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = CoralRed.copy(alpha = 0.12f),
                border = androidx.compose.foundation.BorderStroke(1.dp, CoralRed.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = CoralRed,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = errorMessage ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = CoralRed,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { pendingAttachmentManager.clearError() },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss",
                            tint = CoralRed,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (billImagePath != null) {
            val isPdf = ImageStorageManager.isPdfAttachment(billImagePath)
            val fileExists = ImageStorageManager.imageExists(billImagePath)
            val bitmap = if (!isPdf && fileExists) rememberBitmapFromPath(billImagePath) else null

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isDark) CharcoalCard else AppTheme.colors.surface,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (isDark) GlassBorder else AppTheme.colors.cardBorder
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (isPdf) {
                            openPdfAttachment(context, billImagePath)
                        } else if (fileExists) {
                            showFullscreenReceipt = true
                        }
                    }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isPdf) {
                        // ✅ PDF Document Attachment Icon
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFFEF4444).copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.PictureAsPdf,
                                contentDescription = "PDF Document",
                                tint = Color(0xFFEF4444),
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    } else if (bitmap != null) {
                        // ✅ Image Preview
                        Image(
                            bitmap = bitmap,
                            contentDescription = "Receipt Preview",
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        // Inaccessible / Missing file placeholder
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isDark) CharcoalSurface else Color(0xFFF1F5F9)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.ReceiptLong, contentDescription = null, tint = AppTheme.colors.textTertiary)
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        if (isPdf) {
                            Text(
                                text = ImageStorageManager.getAttachmentFileName(billImagePath),
                                style = MaterialTheme.typography.bodyMedium,
                                color = AppTheme.colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "PDF Document • ${ImageStorageManager.getAttachmentFileSizeFormatted(billImagePath)} • Tap to view",
                                style = MaterialTheme.typography.labelSmall,
                                color = AppTheme.colors.primaryAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else if (fileExists) {
                            Text(
                                text = "Bill receipt attached",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AppTheme.colors.textPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Tap to view full receipt",
                                style = MaterialTheme.typography.labelSmall,
                                color = AppTheme.colors.primaryAccent
                            )
                        } else {
                            Text(
                                text = "Attachment missing or deleted",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CoralRed,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Tap replace to attach a new file",
                                style = MaterialTheme.typography.labelSmall,
                                color = AppTheme.colors.textSecondary
                            )
                        }
                    }

                    // Action to replace
                    IconButton(onClick = {
                        pendingAttachmentManager.preparePicker(isPdfOnly = false)
                        documentLauncher.launch(arrayOf("image/*", "application/pdf"))
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Replace", tint = AppTheme.colors.textSecondary)
                    }
                }
            }

            if (showFullscreenReceipt && !isPdf) {
                FullScreenReceiptDialog(
                    imagePath = billImagePath,
                    title = "Bill Receipt",
                    onDismiss = { showFullscreenReceipt = false }
                )
            }
        } else {
            // Pick options (Camera or Document Picker)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        try {
                            val uri = pendingAttachmentManager.prepareCameraCapture(context)
                            cameraLauncher.launch(uri)
                        } catch (e: Exception) {
                            android.util.Log.e("BillAttachment", "Failed to launch camera", e)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = AppTheme.colors.textPrimary
                    ),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        if (isDark) GlassBorder else AppTheme.colors.cardBorder
                    )
                ) {
                    Icon(
                        Icons.Default.CameraAlt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = AppTheme.colors.primaryAccent
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Take Photo", style = MaterialTheme.typography.labelSmall)
                }

                OutlinedButton(
                    onClick = {
                        pendingAttachmentManager.preparePicker(isPdfOnly = false)
                        documentLauncher.launch(arrayOf("image/*", "application/pdf"))
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = AppTheme.colors.textPrimary
                    ),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        if (isDark) GlassBorder else AppTheme.colors.cardBorder
                    )
                ) {
                    Icon(
                        Icons.Default.AttachFile,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = AppTheme.colors.primaryAccent
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Image or PDF", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

// ✅ Safe helper to launch PDF documents in external viewer via FileProvider
fun openPdfAttachment(context: Context, filePath: String) {
    try {
        val file = File(filePath)
        if (!file.exists()) return
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(android.content.Intent.createChooser(intent, "Open Bill PDF"))
    } catch (_: Exception) {
        // Ignored or toast if no viewer installed
    }
}

/**
 * Fullscreen dialog with interactive zoom and pan for receipts.
 */
@Composable
fun FullScreenReceiptDialog(
    imagePath: String,
    title: String = "Bill Receipt",
    onDismiss: () -> Unit
) {
    val bitmap = rememberBitmapFromPath(imagePath)
    var scale by remember { mutableStateOf(1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.Black.copy(alpha = 0.95f)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Header bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                }

                // Zoomable image container
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 5f)
                                if (scale > 1f) {
                                    offsetX += pan.x
                                    offsetY += pan.y
                                } else {
                                    offsetX = 0f
                                    offsetY = 0f
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "Full Receipt",
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offsetX,
                                    translationY = offsetY
                                ),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        CircularProgressIndicator(color = VibrantCyan)
                    }
                }

                // Reset zoom pill
                if (scale > 1f) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = CharcoalCard.copy(alpha = 0.8f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 24.dp)
                            .clickable {
                                scale = 1f
                                offsetX = 0f
                                offsetY = 0f
                            }
                    ) {
                        Text(
                            text = "Reset Zoom",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Full-screen Friend Profile Photo Viewer with pinch-to-zoom and explicit Change / Remove actions.
 */
@Composable
fun FriendPhotoViewerDialog(
    friendName: String,
    profileImagePath: String?,
    onDismiss: () -> Unit,
    onChangePhoto: () -> Unit,
    onRemovePhoto: (() -> Unit)? = null
) {
    val bitmap = rememberBitmapFromPath(profileImagePath)
    var scale by remember { mutableStateOf(1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.Black.copy(alpha = 0.96f)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = friendName,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                }

                // Photo or Initials Placeholder
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 5f)
                                if (scale > 1f) {
                                    offsetX += pan.x
                                    offsetY += pan.y
                                } else {
                                    offsetX = 0f
                                    offsetY = 0f
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "$friendName Profile Photo",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offsetX,
                                    translationY = offsetY
                                ),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        FriendAvatar(
                            name = friendName,
                            profileImagePath = null,
                            modifier = Modifier.size(180.dp)
                        )
                    }
                }

                // Bottom Action Bar: Change Photo & optional Remove Photo
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (profileImagePath != null && onRemovePhoto != null) {
                        OutlinedButton(
                            onClick = {
                                onRemovePhoto()
                                onDismiss()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(14.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, CoralRed.copy(alpha = 0.7f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralRed)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Remove", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Button(
                        onClick = {
                            onDismiss()
                            onChangePhoto()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AppTheme.colors.primaryAccent,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (profileImagePath != null) "Change Photo" else "Add Photo",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
