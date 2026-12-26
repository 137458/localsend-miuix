package org.localsend.miuix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.network.WebShareHtmlRenderer
import org.localsend.miuix.webshare.WebShareCopy

class WebShareCopyTest {
    @Test
    fun englishBrowserGetsEnglishPageCopy() {
        val copy = WebShareCopy.fromAcceptLanguage("en-US,en;q=0.9,zh;q=0.8")
        assertEquals("en", copy.htmlLang)
        assertEquals("Download", copy.download)
        assertEquals("Click to choose files or drop them here", copy.dropzoneText)
        assertTrue(copy.pageTitle("Pixel").contains("LocalSend LAN Transfer"))
        assertFalse(copy.dropzoneText.contains("拖拽"))
    }

    @Test
    fun chineseHeaderKeepsChinesePageCopy() {
        val copy = WebShareCopy.fromAcceptLanguage("zh-CN,zh;q=0.9,en;q=0.8")
        assertEquals("zh-CN", copy.htmlLang)
        assertEquals("下载", copy.download)
        assertTrue(copy.dropzoneText.contains("拖拽"))
    }

    @Test
    fun nonChineseLanguagesAndMissingHeaderFallBackToEnglish() {
        assertEquals("en", WebShareCopy.fromAcceptLanguage(null).htmlLang)
        assertEquals("en", WebShareCopy.fromAcceptLanguage("").htmlLang)
        assertEquals("en", WebShareCopy.fromAcceptLanguage("   ").htmlLang)
        assertEquals("en", WebShareCopy.fromAcceptLanguage("en-US,en;q=0.9").htmlLang)
        assertEquals("en", WebShareCopy.fromAcceptLanguage("de-DE,de;q=0.9").htmlLang)
        assertEquals("en", WebShareCopy.fromAcceptLanguage("fr-FR,fr;q=0.8").htmlLang)
        assertEquals("en", WebShareCopy.fromAcceptLanguage("ja-JP,ja;q=0.9").htmlLang)
        assertEquals("en", WebShareCopy.fromAcceptLanguage("xx-YY").htmlLang)
        assertEquals("zh-CN", WebShareCopy.fromAcceptLanguage("zh-TW").htmlLang)
    }

    @Test
    fun qualityValuesPreferHigherLanguage() {
        assertFalse(WebShareCopy.prefersChinese("en;q=0.8,zh;q=0.4"))
        assertTrue(WebShareCopy.prefersChinese("zh;q=0.9,en;q=0.3"))
    }

    @Test
    fun browserModelUsesCopyLanguage() {
        assertEquals(
            "Mac 浏览器",
            WebShareCopy.browserModel("Mozilla/5.0 (Macintosh; Intel Mac OS X)", WebShareCopy.Chinese),
        )
        assertEquals(
            "Mac browser",
            WebShareCopy.browserModel("Mozilla/5.0 (Macintosh; Intel Mac OS X)", WebShareCopy.English),
        )
    }

    @Test
    fun jsPayloadEscapesQuotesAndMatchesLanguage() {
        val en = WebShareCopy.English.toJsObject()
        assertTrue(en.contains("\"download\"").not())
        assertTrue(en.contains("\"copied\":\"Copied to clipboard\""))
        assertFalse(en.contains("已复制"))
        val zh = WebShareCopy.Chinese.toJsObject()
        assertTrue(zh.contains("\"copied\":\"已复制到剪贴板\""))
    }

    @Test
    fun blankOrNilHeaderIsNotChinese() {
        assertFalse(WebShareCopy.prefersChinese(null))
        assertFalse(WebShareCopy.prefersChinese(""))
        assertFalse(WebShareCopy.prefersChinese("   "))
    }

    @Test
    fun qualityWeightsWithTiePreferChinese() {
        assertFalse(WebShareCopy.prefersChinese("en-US,en;q=0.9"))
        assertFalse(WebShareCopy.prefersChinese("zh;q=0.5,en;q=0.9"))
        // 等权重时按中文处理，英文必须严格更高才选中
        assertTrue(WebShareCopy.prefersChinese("en,zh"))
    }

    @Test
    fun fromAcceptLanguageResolvesHtmlLang() {
        assertEquals("en", WebShareCopy.fromAcceptLanguage("en-GB").htmlLang)
        assertEquals("zh-CN", WebShareCopy.fromAcceptLanguage("zh-Hans-CN").htmlLang)
    }

    @Test
    fun browserModelMapsUserAgentFamilies() {
        val zh = WebShareCopy.Chinese
        assertEquals(zh.modelPc, WebShareCopy.browserModel("Mozilla/5.0 (Windows NT 10.0; Win64)", zh))
        assertEquals(zh.modelIphone, WebShareCopy.browserModel("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0)", zh))
        assertEquals(zh.modelIpad, WebShareCopy.browserModel("Mozilla/5.0 (iPad; CPU OS 17_0)", zh))
        assertEquals(zh.modelAndroid, WebShareCopy.browserModel("Mozilla/5.0 (Linux; Android 14)", zh))
        assertEquals(zh.modelWeb, WebShareCopy.browserModel("Unknown agent", zh))

        val en = WebShareCopy.English
        assertEquals("PC browser", WebShareCopy.browserModel("Mozilla/5.0 (Windows NT 10.0)", en))
        assertEquals("Linux browser", WebShareCopy.browserModel("Mozilla/5.0 (X11; Linux x86_64)", en))
    }

    @Test
    fun titleAndLabelHelpersEmbedArguments() {
        val copy = WebShareCopy.Chinese
        assertEquals("Pixel - LocalSend 局域网快传", copy.pageTitle("Pixel"))
        assertEquals("3 条", copy.textCountLabel(3))
        assertEquals(0, copy.textCountLabel(0).indexOf("0"))
    }

    @Test
    fun jsMapExposesAllLocalizedChromeStrings() {
        val copy = WebShareCopy.Chinese
        assertEquals(40, copy.jsMap().size)
        assertEquals(copy.copied, copy.jsMap()["copied"])
        assertEquals(copy.pinPrompt, copy.jsMap()["pinPrompt"])
        assertEquals(copy.modelAndroid, copy.jsMap()["modelAndroid"])
        assertEquals(copy.sendTextTab, copy.jsMap()["sendTextTab"])
        assertEquals(copy.preview, copy.jsMap()["preview"])
        assertEquals(copy.previewTooLarge, copy.jsMap()["previewTooLarge"])
        assertEquals(copy.cancel, copy.jsMap()["cancel"])
    }

    @Test
    fun enhancedWebShareCopyProvidesLocalizedText() {
        val zh = WebShareCopy.Chinese
        assertEquals("发送文本", zh.sendTextTab)
        assertEquals("上传文件", zh.sendFileTab)
        assertEquals("预览", zh.preview)
        assertEquals("取消", zh.cancel)

        val en = WebShareCopy.English
        assertEquals("Send Text", en.sendTextTab)
        assertEquals("Upload Files", en.sendFileTab)
        assertEquals("Preview", en.preview)
        assertEquals("Cancel", en.cancel)
    }

    @Test
    fun previewableFileTypesDistinguishMultimediaAndArchives() {
        assertTrue(WebShareHtmlRenderer.isPreviewable("image/png", "photo.png"))
        assertTrue(WebShareHtmlRenderer.isPreviewable("video/mp4", "clip.mp4"))
        assertTrue(WebShareHtmlRenderer.isPreviewable("audio/mpeg", "song.mp3"))
        assertTrue(WebShareHtmlRenderer.isPreviewable("text/plain", "notes.txt"))
        assertTrue(WebShareHtmlRenderer.isPreviewable("application/json", "config.json"))

        assertFalse(WebShareHtmlRenderer.isPreviewable("application/zip", "archive.zip"))
        assertFalse(WebShareHtmlRenderer.isPreviewable("application/vnd.android.package-archive", "app.apk"))
    }

    @Test
    fun toJsObjectEscapesQuotesBackslashesAndNewlines() {
        val copy =
            WebShareCopy.Chinese.copy(
                copied = "line1\nline2",
                copyFailed = "quote\"here",
                waitingConfirm = "back\\slash",
            )
        val js = copy.toJsObject()
        assertTrue(js.startsWith("{"))
        assertTrue(js.endsWith("}"))
        assertTrue(js.contains("\"copied\":\"line1\\nline2\""))
        assertTrue(js.contains("\"copyFailed\":\"quote\\\"here\""))
        assertTrue(js.contains("\"waitingConfirm\":\"back\\\\slash\""))
        // 原始值不受转义影响
        assertEquals("line1\nline2", copy.jsMap()["copied"])
    }

    @Test
    fun htmlRendererGeneratesInteractiveElements() {
        val session =
            org.localsend.miuix.model.ShareSession(
                sessionId = "s1",
                files =
                    listOf(
                        org.localsend.miuix.model.FileItem(
                            id = "f1",
                            name = "pic.png",
                            size = 1024,
                            mimeType = "image/png",
                            token = "t1",
                        ),
                    ),
            )
        val html = WebShareHtmlRenderer.buildWebShareHtml("DeviceA", session, WebShareCopy.Chinese)

        assertTrue(html.contains("previewModal"))
        assertTrue(html.contains("preview-btn"))
        assertTrue(html.contains("tabBtnFile"))
        assertTrue(html.contains("tabBtnText"))
        assertTrue(html.contains("sendTextInput"))
        assertTrue(html.contains("sendTextToPhone"))
        assertTrue(html.contains("updateBanner"))
        assertTrue(html.contains("cancelUpload"))
    }

    @Test
    fun textCopyTargetsUseLocalIdsInsteadOfRemoteFileIds() {
        val firstId = "remote-'\"<>&"
        val secondId = "remote-second"
        val session =
            org.localsend.miuix.model.ShareSession(
                sessionId = "s1",
                files =
                    listOf(
                        org.localsend.miuix.model.FileItem(
                            id = firstId,
                            name = "first.txt",
                            size = 5,
                            mimeType = "text/plain",
                            textContent = "First",
                        ),
                        org.localsend.miuix.model.FileItem(
                            id = secondId,
                            name = "second.txt",
                            size = 6,
                            mimeType = "text/plain",
                            textContent = "Second",
                        ),
                    ),
            )

        val html = WebShareHtmlRenderer.buildWebShareHtml("DeviceA", session, WebShareCopy.English)

        assertFalse("Remote text ID appeared in rendered HTML", html.contains(firstId))
        assertFalse("Remote text ID appeared in rendered HTML", html.contains(secondId))
        assertTrue(html.contains("id=\"text-0\">First</pre>"))
        assertTrue(html.contains("id=\"text-1\">Second</pre>"))
        assertTrue(html.contains("onclick=\"copyText(this)\" data-text-id=\"text-0\""))
        assertTrue(html.contains("onclick=\"copyText(this)\" data-text-id=\"text-1\""))
    }

    @Test
    fun previewMetadataIsStoredAsEscapedAttributesNotInterpolatedJavaScript() {
        val fileName = "Notes '07' <draft> & \"review\".txt"
        val mimeType = "text/plain; label=\"notes & 'review'\""
        val session =
            org.localsend.miuix.model.ShareSession(
                sessionId = "s1",
                files =
                    listOf(
                        org.localsend.miuix.model.FileItem(
                            id = "f1",
                            name = fileName,
                            size = 12,
                            mimeType = mimeType,
                            token = "t1",
                        ),
                    ),
            )

        val html = WebShareHtmlRenderer.buildWebShareHtml("DeviceA", session, WebShareCopy.Chinese)

        assertTrue(html.contains("onclick=\"openPreview(this)\""))
        assertTrue(html.contains("data-preview-name=\"Notes &#39;07&#39; &lt;draft&gt; &amp; &quot;review&quot;.txt\""))
        assertTrue(html.contains("data-preview-mime=\"text/plain; label=&quot;notes &amp; &#39;review&#39;&quot;\""))
        assertFalse(html.contains("onclick=\"openPreview('"))
    }

    @Test
    fun oversizedMediaWithTextExtensionKeepsPreviewAvailable() {
        val files =
            listOf(
                "image/png" to "photo.txt",
                "video/mp4" to "video.md",
                "audio/mpeg" to "audio.log",
            ).map { (mimeType, name) ->
                org.localsend.miuix.model.FileItem(
                    id = name,
                    name = name,
                    size = 1024L * 1024L + 1L,
                    mimeType = mimeType,
                )
            }
        val session =
            org.localsend.miuix.model
                .ShareSession(sessionId = "s1", files = files)

        val html = WebShareHtmlRenderer.buildWebShareHtml("DeviceA", session, WebShareCopy.English)

        files.forEach { file ->
            assertTrue("Media preview was disabled for ${file.name}", html.contains("data-preview-name=\"${file.name}\""))
        }
    }

    @Test
    fun oversizedTextMimeWithMediaExtensionKeepsPreviewAvailable() {
        val files =
            listOf(
                "text/plain" to "notes.png",
                "application/json" to "settings.mp4",
                "application/xml" to "document.mp3",
            ).map { (mimeType, name) ->
                org.localsend.miuix.model.FileItem(
                    id = name,
                    name = name,
                    size = 1024L * 1024L + 1L,
                    mimeType = mimeType,
                )
            }
        val session =
            org.localsend.miuix.model
                .ShareSession(sessionId = "s1", files = files)

        val html = WebShareHtmlRenderer.buildWebShareHtml("DeviceA", session, WebShareCopy.English)

        files.forEach { file ->
            assertTrue("Media preview was disabled for ${file.name}", html.contains("data-preview-name=\"${file.name}\""))
        }
    }

    @Test
    fun oversizedTextPreviewShowsLimitNoticeAndKeepsDownloadAvailable() {
        val session =
            org.localsend.miuix.model.ShareSession(
                sessionId = "s1",
                files =
                    listOf(
                        org.localsend.miuix.model.FileItem(
                            id = "small",
                            name = "small.txt",
                            size = 1024L * 1024L,
                            mimeType = "text/plain",
                            token = "small-token",
                        ),
                        org.localsend.miuix.model.FileItem(
                            id = "large",
                            name = "large.txt",
                            size = 1024L * 1024L + 1L,
                            mimeType = "text/plain",
                            token = "large-token",
                        ),
                    ),
            )

        val html = WebShareHtmlRenderer.buildWebShareHtml("DeviceA", session, WebShareCopy.Chinese)

        assertTrue(html.contains("data-preview-name=\"small.txt\""))
        assertFalse(html.contains("data-preview-name=\"large.txt\""))
        assertTrue(html.contains("文本预览仅支持不超过 1 MiB 的文件，请下载查看。"))
        assertTrue(html.contains("download=\"large.txt\""))
        assertTrue(html.contains("totalBytes > MAX_TEXT_PREVIEW_BYTES"))
        assertTrue(html.contains("reader.cancel(limitError)"))
    }

    @Test
    fun webShareRunsImmediateAndPeriodicChecksWithoutPromptingForPin() {
        val html = WebShareHtmlRenderer.buildWebShareHtml("DeviceA", null, WebShareCopy.English)
        val pollingScript =
            html
                .substringAfter("function checkShareUpdates() {", "")
                .substringBefore("function registerBrowserDevice()")

        assertTrue(pollingScript.isNotEmpty())
        assertFalse("Background polling should not prompt for the PIN", pollingScript.contains("prompt("))
        assertTrue("Background polling should use the browser authorization cookie", pollingScript.contains("prepareShareDownload()"))
        assertTrue(
            "The check should run once before starting the polling timer",
            Regex("""}\s*checkShareUpdates\(\);\s*setInterval\(checkShareUpdates, 4000\);""").containsMatchIn(pollingScript),
        )
    }

    @Test
    fun webSharePinEntryUsesPostBodyAndBrowserCookieAuthorization() {
        val pinPage = WebShareHtmlRenderer.buildPinRequiredHtml(WebShareCopy.English)
        val html = WebShareHtmlRenderer.buildWebShareHtml("DeviceA", null, WebShareCopy.English)
        val prepareDownload =
            html
                .substringAfter("function prepareShareDownload() {", "")
                .substringBefore("function submitBrowserPin(pin)")

        assertTrue(pinPage.contains("<form action=\"/\" method=\"post\">"))
        assertTrue(pinPage.contains("name=\"pin\" type=\"password\""))
        assertTrue(html.contains("body: 'pin=' + encodeURIComponent(pin)"))
        assertTrue(prepareDownload.contains("credentials: 'same-origin'"))
        assertFalse(prepareDownload.contains("pin="))
        assertFalse(html.contains("currentPin"))
    }

    @Test
    fun webShareDownloadAndPreviewActionsUseAuthorizationHandlers() {
        val session =
            org.localsend.miuix.model.ShareSession(
                sessionId = "share-session",
                files =
                    listOf(
                        org.localsend.miuix.model
                            .FileItem(id = "image", name = "photo.png", size = 10, mimeType = "image/png"),
                        org.localsend.miuix.model
                            .FileItem(id = "notes", name = "notes.txt", size = 10, mimeType = "text/plain"),
                    ),
            )

        val html = WebShareHtmlRenderer.buildWebShareHtml("DeviceA", session, WebShareCopy.English)

        val downloadClick = "onclick=\"downloadShareFile(event, this)\""
        assertTrue(html.contains("download=\"photo.png\" $downloadClick"))
        assertTrue(html.contains("download=\"notes.txt\" $downloadClick"))
        assertTrue(html.contains("class=\"btn-zip\" download $downloadClick"))
        assertTrue(html.contains("id=\"previewDownloadBtn\" class=\"btn btn-primary\" href=\"#\" download $downloadClick"))
        assertTrue(html.contains("onclick=\"openPreview(this)\""))
    }
}
