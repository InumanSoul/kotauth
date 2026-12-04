package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.IMAGE_MAX_BYTES
import com.kauth.domain.model.isAssetPath
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.FormEncType
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.classes
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.id
import kotlinx.html.img
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.summary

/**
 * One uploadable image: preview, its own multipart upload form and remove form, and the plain URL
 * field behind "Use URL instead". The URL field and its `…Rendered` twin join the page's main form
 * through the `form` attribute, so this must sit outside that form (forms cannot nest).
 */
internal fun FlowContent.imageSlot(
    label: String,
    currentUrl: String?,
    uploadAction: String,
    removeAction: String,
    urlFieldName: String,
    urlFormId: String,
    hint: String,
    // What the page was rendered from; differs from [currentUrl] only when a refused save shows typed input.
    renderedUrl: String? = currentUrl,
) {
    val current = currentUrl?.takeIf { it.isNotBlank() }
    val fieldId = "field-$urlFieldName"
    val fileId = "image-$urlFieldName"
    div("image-slot") {
        attributes["data-image-slot"] = ""
        label("edit-row__label") {
            htmlFor = fileId
            +label
        }
        div("image-slot__row") {
            div("image-slot__preview") {
                if (current != null) {
                    img(src = current, alt = label)
                } else {
                    span("image-slot__empty") { +EnglishStrings.IMAGE_NONE }
                }
            }
            div("image-slot__actions") {
                form(action = uploadAction, encType = FormEncType.multipartFormData, method = FormMethod.post) {
                    classes = setOf("image-slot__upload")
                    input(type = InputType.file, name = IMAGE_FIELD) {
                        id = fileId
                        accept = "image/png,image/jpeg,image/webp"
                        required = true
                        attributes["data-max-bytes"] = IMAGE_MAX_BYTES.toString()
                        attributes["data-too-large"] = EnglishStrings.IMAGE_TOO_LARGE
                        attributes["data-unsupported"] = EnglishStrings.IMAGE_UNSUPPORTED_TYPE
                        attributes["data-unsaved"] = EnglishStrings.IMAGE_UNSAVED_CHANGES
                    }
                    button(type = ButtonType.submit) {
                        classes = setOf("btn", "btn--ghost", "btn--sm")
                        +EnglishStrings.IMAGE_UPLOAD
                    }
                }
                if (current != null) {
                    form(action = removeAction, method = FormMethod.post) {
                        button(type = ButtonType.submit) {
                            classes = setOf("btn", "btn--danger", "btn--sm")
                            attributes["aria-label"] = "${EnglishStrings.IMAGE_REMOVE} — $label"
                            +EnglishStrings.IMAGE_REMOVE
                        }
                    }
                }
            }
        }
        p("image-slot__error") {
            attributes["role"] = "alert"
            attributes["hidden"] = ""
        }
        div("edit-row__hint") { +"$hint ${EnglishStrings.IMAGE_FORMATS_HINT}" }
        details("image-slot__url") {
            if (current != null && !isAssetPath(current)) attributes["open"] = ""
            summary { +EnglishStrings.IMAGE_USE_URL_INSTEAD }
            label("image-slot__url-label") {
                htmlFor = fieldId
                +EnglishStrings.IMAGE_URL_FIELD
            }
            // Text, not url: an uploaded image's path is relative, which a url input refuses on submit.
            input(type = InputType.text, name = urlFieldName) {
                classes = setOf("edit-row__field")
                id = fieldId
                attributes["form"] = urlFormId
                attributes["inputmode"] = "url"
                placeholder = "https://cdn.example.com/image.png"
                value = current.orEmpty()
            }
        }
        input(type = InputType.hidden, name = "${urlFieldName}Rendered") {
            attributes["form"] = urlFormId
            value = renderedUrl?.takeIf { it.isNotBlank() }.orEmpty()
        }
    }
}
