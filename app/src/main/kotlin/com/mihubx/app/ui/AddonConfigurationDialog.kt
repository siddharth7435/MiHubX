package com.mihubx.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mihubx.app.AppUiState
import com.mihubx.app.MainViewModel

@Composable
internal fun AddonConfigurationDialog(state: AppUiState, vm: MainViewModel) {
    val provider = state.providers.firstOrNull { it.key == state.addonConfigProviderKey } ?: return
    AlertDialog(
        onDismissRequest = { if (!state.addonConfigBusy) vm.closeAddonSetup() },
        title = { Text("SET UP ${provider.name}", color = Paper, fontSize = 16.sp) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Text("These fields come from the provider manifest. Required credentials are supplied by you and stored in the encrypted add-on URL on this device.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                if (provider.configurationRequired) Text("This provider marks configuration as required. The manifest may not flag every credential as a required field; follow its setup requirements.", color = Color(0xFFD59C79), fontSize = 11.sp, lineHeight = 16.sp)
                provider.configFields.forEach { field ->
                    Text(field.title + if (field.required) " · required" else "", color = Paper, fontSize = 11.sp)
                    when (field.type) {
                        "checkbox" -> {
                            val checked = state.addonConfigValues[field.key]?.let { it in setOf("checked", "on", "true") } == true
                            ActionChip(if (checked) "ON" else "OFF", selected = checked, onClick = {
                                vm.setAddonConfigValue(field.key, if (checked) "" else "checked")
                            })
                        }
                        "select" -> {
                            var expanded by remember(provider.key, field.key) { mutableStateOf(false) }
                            Box {
                                ActionChip(state.addonConfigValues[field.key]?.takeIf(String::isNotBlank) ?: "CHOOSE", onClick = { expanded = true })
                                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                    field.options.forEach { option ->
                                        DropdownMenuItem(
                                            text = { Text(option, color = Paper, fontSize = 12.sp) },
                                            onClick = { vm.setAddonConfigValue(field.key, option); expanded = false },
                                        )
                                    }
                                }
                            }
                        }
                        else -> InputField(
                            value = state.addonConfigValues[field.key].orEmpty(),
                            onValueChange = { vm.setAddonConfigValue(field.key, it) },
                            placeholder = if (field.required) "Required" else "Optional",
                            modifier = Modifier.fillMaxWidth(),
                            password = field.type == "password",
                        )
                    }
                }
                state.providerMessage?.let {
                    Text(it, color = Color(0xFFD59C79), fontSize = 11.sp, lineHeight = 15.sp)
                }
            }
        },
        confirmButton = {
            ActionChip(if (state.addonConfigBusy) "SAVING…" else "SAVE & TEST", enabled = !state.addonConfigBusy, onClick = vm::saveAddonSetup)
        },
        dismissButton = {
            ActionChip("CANCEL", enabled = !state.addonConfigBusy, onClick = vm::closeAddonSetup)
        },
        containerColor = Panel,
    )
}
