package com.gencode.app.client.chat.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.client.chat.data.FieldInput
import com.gencode.app.client.chat.data.FieldProblem
import com.gencode.app.client.chat.data.FormItem
import com.gencode.app.client.chat.data.FormLogic
import com.gencode.app.client.chat.data.FormLogic.allowsCustom
import com.gencode.app.client.chat.data.PermissionStatus
import com.gencode.app.core.api.FormField
import com.gencode.app.core.api.FormOption
import kotlinx.serialization.json.JsonObject

/**
 * Yapay zekânın sorduğu soru kartı (OpenCode "form"; `question` aracı da bunu kullanır).
 *
 * Her soru başlığı ve tam metniyle gösterilir; seçenekler, uzun etiket ve açıklamaları kesilmeden okunabilsin diye
 * tam genişlikte satırlar olarak listelenir (tek seçimde radyo, çoklu seçimde onay kutusu). Seçim, doğrulama ve
 * gönderilecek yanıt [FormLogic]'te, OpenCode'un kurallarıyla aynı şekilde hesaplanır. Yanıtlanınca tek satıra iner.
 */
@Composable
fun FormCard(
    item: FormItem,
    /** `null`: soruyu yanıtlamadan kapat. */
    onAnswer: (JsonObject?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (item.status == PermissionStatus.RESOLVED) {
        ResolvedFormRow(item, modifier)
        return
    }
    // Alanlar sonradan gelirse (önce yanıt olayı görüldüyse) girdiler yeniden kurulsun.
    val inputs = remember(item.formId, item.fields) {
        mutableStateMapOf<String, FieldInput>().apply { putAll(FormLogic.initialInputs(item.fields)) }
    }
    val busy = item.status == PermissionStatus.SENDING
    val visible = FormLogic.visibleFields(item.fields, inputs)
    val problems = FormLogic.problems(item.fields, inputs)
    val canSubmit = !busy && problems.isEmpty()
    val numbered = item.isQuestion && visible.size > 1

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.secondary),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                // `question` aracının başlığı OpenCode'da sabit İngilizce "Questions"; yerine kendi başlığımızı yaz.
                if (item.isQuestion || item.title.isBlank()) stringResource(R.string.chat_form_title) else item.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            visible.forEachIndexed { index, f ->
                FieldEditor(
                    field = f,
                    input = inputs[f.key] ?: FieldInput(),
                    problem = problems[f.key],
                    counter = if (numbered) stringResource(R.string.chat_form_question_count, index + 1, visible.size) else null,
                    busy = busy,
                ) { inputs[f.key] = it }
            }
            item.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.chat_form_sending), style = MaterialTheme.typography.bodySmall)
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onAnswer(FormLogic.buildAnswer(item.fields, inputs.toMap())) },
                        enabled = canSubmit,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.chat_form_submit)) }
                    OutlinedButton(onClick = { onAnswer(null) }, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.chat_form_dismiss))
                    }
                }
            }
        }
    }
}

@Composable
private fun FieldEditor(
    field: FormField,
    input: FieldInput,
    problem: FieldProblem?,
    counter: String?,
    busy: Boolean,
    onChange: (FieldInput) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FieldHeader(field, counter)
        when (field.type) {
            "boolean" -> Row(
                Modifier.fillMaxWidth().toggleable(
                    value = input.flag,
                    enabled = !busy,
                    role = Role.Switch,
                    onValueChange = { onChange(input.copy(flag = it)) },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(field.title ?: field.key, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = input.flag, onCheckedChange = null, enabled = !busy)
            }
            "external" -> {
                val context = LocalContext.current
                field.url?.let { url ->
                    TextButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        },
                        enabled = !busy,
                    ) { Text(stringResource(R.string.chat_form_open_link), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                ChoiceRow(
                    label = stringResource(R.string.chat_form_external_done),
                    description = null,
                    selected = input.acknowledged,
                    multi = true,
                    enabled = !busy,
                ) { onChange(input.copy(acknowledged = !input.acknowledged)) }
            }
            else -> {
                val multi = field.type == "multiselect"
                if (multi && field.options.isNotEmpty()) {
                    Text(
                        stringResource(R.string.chat_form_pick_many),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                field.options.forEach { opt ->
                    OptionRow(opt, selected = opt.value in input.selected, multi = multi, enabled = !busy) {
                        onChange(FormLogic.toggleOption(field, input, opt.value))
                    }
                }
                if (field.allowsCustom()) {
                    OutlinedTextField(
                        value = input.text,
                        onValueChange = { onChange(FormLogic.typeCustom(field, input, it)) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(field.placeholder ?: stringResource(R.string.chat_form_custom_hint))
                        },
                        singleLine = field.type == "number" || field.type == "integer",
                        maxLines = 6,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = when (field.type) {
                                "number" -> KeyboardType.Decimal
                                "integer" -> KeyboardType.Number
                                else -> KeyboardType.Text
                            },
                        ),
                    )
                }
            }
        }
        // "Zorunlu" uyarısı gönder düğmesinin kapalı olmasıyla zaten anlaşılır; diğerlerini hemen göster.
        problem?.takeIf { it != FieldProblem.Required }?.let {
            Text(problemText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** Sorunun başlığı (kısa etiket) ve tam metni. `question` aracında başlık = kısa konu, açıklama = sorunun kendisi. */
@Composable
private fun FieldHeader(field: FormField, counter: String?) {
    val title = field.title?.takeIf { it.isNotBlank() }
    val description = field.description?.takeIf { it.isNotBlank() }
    if (field.type == "boolean" && description == null) return // başlık anahtarın yanında yazılı
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val overline = listOfNotNull(counter, title.takeIf { description != null }).joinToString(" · ")
        if (overline.isNotEmpty()) {
            Text(
                overline + if (field.required) " *" else "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary,
                fontWeight = FontWeight.SemiBold,
            )
        }
        val main = description ?: title ?: field.key
        Text(
            main + if (field.required && overline.isEmpty()) " *" else "",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun OptionRow(option: FormOption, selected: Boolean, multi: Boolean, enabled: Boolean, onClick: () -> Unit) {
    ChoiceRow(option.label, option.description, selected, multi, enabled, onClick)
}

/** Tam genişlikte seçenek satırı: etiket ve açıklama sarılır, hiçbir zaman kesilmez. Satırın tamamı dokunulabilir. */
@Composable
private fun ChoiceRow(
    label: String,
    description: String?,
    selected: Boolean,
    multi: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val clickable = if (multi) {
        Modifier.toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
    } else {
        Modifier.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (selected) colors.secondary.copy(alpha = 0.18f) else colors.surface.copy(alpha = 0.35f),
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) colors.secondary else colors.outlineVariant),
    ) {
        Row(
            Modifier.then(clickable).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Dokunma satırın tamamında; denetimin kendi tıklaması kapalı (çift tetiklenmesin).
            if (multi) {
                Checkbox(checked = selected, onCheckedChange = null, enabled = enabled)
            } else {
                RadioButton(selected = selected, onClick = null, enabled = enabled)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = colors.onSecondaryContainer,
                )
                description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun problemText(p: FieldProblem): String = when (p) {
    FieldProblem.Required -> stringResource(R.string.chat_form_err_required)
    is FieldProblem.TooFew -> stringResource(R.string.chat_form_err_too_few, p.min)
    is FieldProblem.TooMany -> stringResource(R.string.chat_form_err_too_many, p.max)
    FieldProblem.NotANumber -> stringResource(R.string.chat_form_err_number)
    FieldProblem.NotAnInteger -> stringResource(R.string.chat_form_err_integer)
    is FieldProblem.TooSmall -> stringResource(R.string.chat_form_err_too_small, plain(p.min))
    is FieldProblem.TooLarge -> stringResource(R.string.chat_form_err_too_large, plain(p.max))
    is FieldProblem.TooShort -> stringResource(R.string.chat_form_err_too_short, p.min)
    is FieldProblem.TooLong -> stringResource(R.string.chat_form_err_too_long, p.max)
}

private fun plain(v: Double): String = if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()

@Composable
private fun ResolvedFormRow(item: FormItem, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (item.cancelled) Icons.Filled.Close else Icons.Filled.Check, null, Modifier.size(16.dp),
            tint = if (item.cancelled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
        val summary = if (item.cancelled) {
            stringResource(R.string.chat_form_cancelled)
        } else {
            FormLogic.summarize(item.fields, item.answer) ?: stringResource(R.string.chat_form_answered)
        }
        Text(
            buildString {
                if (item.title.isNotBlank() && !item.isQuestion) append(item.title).append(": ")
                append(summary)
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
