package com.example.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.FcmSyncState
import com.example.data.SupabaseAuthState
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BearCrimsonContainer
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.CardShape
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.InfoCyanContainer
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SegControlShape
import com.example.ui.theme.SegItemShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountAuthSheet(
    authState: SupabaseAuthState,
    fcmSyncState: FcmSyncState,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String) -> Unit,
    onSignOut: () -> Unit,
    onSyncFcmToken: () -> Unit,
    onClearFeedback: () -> Unit,
    onDismiss: () -> Unit,
    onResendConfirmation: (email: String) -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var isSignUpMode by remember { mutableStateOf(false) }
    var emailInput by remember { mutableStateOf(authState.email ?: "") }
    var passwordInput by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        containerColor = ObsidianBg,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .padding(bottom = 24.dp)
                .testTag("account_auth_sheet")
        ) {
            V2SheetTopBar(
                title = "Account",
                subtitle = "Supabase Auth • FCM Device Token Binding",
                onDismiss = onDismiss
            )

            Spacer(modifier = Modifier.height(14.dp))

            authState.errorMessage?.let { err ->
                Surface(
                    color = BearCrimsonContainer,
                    border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.5f)),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = BearCrimson,
                        modifier = Modifier.padding(12.dp)
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            authState.statusMessage?.let { msg ->
                Surface(
                    color = InfoCyanContainer,
                    border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.5f)),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = InfoCyan,
                        modifier = Modifier.padding(12.dp)
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            val pendingEmail = authState.pendingConfirmationEmail
            if (!authState.isSignedIn && !pendingEmail.isNullOrBlank()) {
                OutlinedButton(
                    onClick = { onResendConfirmation(pendingEmail) },
                    enabled = !authState.isLoading,
                    shape = ButtonShape,
                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .testTag("auth_resend_confirmation_button")
                ) {
                    Text(
                        text = "Resend Confirmation Email",
                        color = BinanceGold,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (authState.isSignedIn) {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Authenticated Profile",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary
                            )
                            V2Badge(text = "SIGNED IN", fgColor = BullEmerald)
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        AuthKvRow(
                            label = "Email",
                            value = authState.email ?: "Unknown",
                            valueColor = TextPrimary
                        )
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))
                        AuthKvRow(
                            label = "Supabase User ID",
                            value = authState.userId?.take(16)?.plus("...") ?: "-",
                            valueColor = TextPrimary
                        )
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))
                        AuthKvRow(
                            label = "Sync Status",
                            value = if (fcmSyncState.supabaseConfigured) "● Synced" else "Local profile active",
                            valueColor = BullEmerald
                        )
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "FCM Device Token",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = TextSecondary
                                )
                                Text(
                                    text = if (fcmSyncState.isSynced) {
                                        fcmSyncState.fcmToken?.take(12)?.let { "Bound ($it...)" } ?: "Bound to this device"
                                    } else {
                                        fcmSyncState.syncStatusMessage
                                    },
                                    style = MonoCaption.copy(fontSize = 11.5.sp),
                                    color = if (fcmSyncState.isSynced) InfoCyan else BinanceGold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = onSyncFcmToken,
                                shape = ButtonShape,
                                border = BorderStroke(1.dp, TerminalBorder),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("Sync", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = InfoCyan)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                OutlinedButton(
                    onClick = onSignOut,
                    shape = ButtonShape,
                    border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .testTag("auth_signout_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Logout,
                        contentDescription = null,
                        tint = BearCrimson,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Sign Out",
                        color = BearCrimson,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                // Segmented Control matching HTML .seg
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = SegControlShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Surface(
                            color = if (!isSignUpMode) TerminalSurface else Color.Transparent,
                            border = if (!isSignUpMode) BorderStroke(1.dp, TerminalBorder) else null,
                            shape = SegItemShape,
                            modifier = Modifier
                                .weight(1f)
                                .clip(SegItemShape)
                                .clickable {
                                    isSignUpMode = false
                                    onClearFeedback()
                                }
                                .testTag("auth_mode_signin")
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 9.dp)) {
                                Text(
                                    text = "Sign In",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = if (!isSignUpMode) BinanceGold else TextSecondary
                                )
                            }
                        }

                        Surface(
                            color = if (isSignUpMode) TerminalSurface else Color.Transparent,
                            border = if (isSignUpMode) BorderStroke(1.dp, TerminalBorder) else null,
                            shape = SegItemShape,
                            modifier = Modifier
                                .weight(1f)
                                .clip(SegItemShape)
                                .clickable {
                                    isSignUpMode = true
                                    onClearFeedback()
                                }
                                .testTag("auth_mode_signup")
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 9.dp)) {
                                Text(
                                    text = "Create Account",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = if (isSignUpMode) BinanceGold else TextSecondary
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "EMAIL",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.2.sp),
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = emailInput,
                    onValueChange = { emailInput = it },
                    placeholder = { Text("trader@domain.com", color = TextMuted) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.MailOutline,
                            contentDescription = "Email",
                            tint = TextSecondary
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = BinanceGold,
                        unfocusedBorderColor = TerminalBorder,
                        focusedContainerColor = TerminalSurfaceHigh,
                        unfocusedContainerColor = TerminalSurfaceHigh,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = BinanceGold
                    ),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_email_input")
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "PASSWORD",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.2.sp),
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = passwordInput,
                    onValueChange = { passwordInput = it },
                    placeholder = { Text("••••••••", color = TextMuted) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Password",
                            tint = TextSecondary
                        )
                    },
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (passwordVisible) "Hide password" else "Show password",
                                tint = TextSecondary
                            )
                        }
                    },
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = BinanceGold,
                        unfocusedBorderColor = TerminalBorder,
                        focusedContainerColor = TerminalSurfaceHigh,
                        unfocusedContainerColor = TerminalSurfaceHigh,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = BinanceGold
                    ),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_password_input")
                )
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = "Minimum 6 characters",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )

                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = {
                        if (isSignUpMode) onSignUp(emailInput, passwordInput)
                        else onSignIn(emailInput, passwordInput)
                    },
                    enabled = !authState.isLoading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BinanceGold,
                        contentColor = Color(0xFF141414),
                        disabledContainerColor = TerminalSurfaceHigh,
                        disabledContentColor = TextMuted
                    ),
                    shape = ButtonShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("auth_submit_button")
                ) {
                    if (authState.isLoading) {
                        CircularProgressIndicator(
                            color = Color(0xFF141414),
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = if (isSignUpMode) "CREATE ACCOUNT" else "SIGN IN",
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = InfoCyan,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(17.dp)
                    )
                    Text(
                        text = "Local market analysis, signal engine, and trade tracking always remain available offline without an account.",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 19.sp),
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthKvRow(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = TextSecondary
        )
        Text(
            text = value,
            style = MonoCaption.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            color = valueColor,
            textAlign = TextAlign.End
        )
    }
}
