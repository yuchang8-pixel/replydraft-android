# ReplyDraft

**Turn a copied message into an editable reply in the chat you already have open.**

A friend sends a screenshot, then asks, “Where did I go wrong in step three?” Add the screenshot and the follow-up to ReplyDraft and tap **Generate**. The draft appears in the same text field, ready to edit and send.

[Download ReplyDraft for Android](../../releases/latest) · [简体中文](README.zh-CN.md)

## From clipboard to chat draft

| When you have… | What you do |
| --- | --- |
| One copied message | Switch to ReplyDraft and tap **Generate from clipboard**. |
| A few messages and a picture | Add them from the clipboard, review the items, and remove anything you want to leave out. Tap **Generate from context** to send them together. |
| A draft worth sending | Edit it in the chat box and send it yourself. Tap **Switch keyboard** to return to your usual keyboard. |

ReplyDraft is an Android input method with English and Simplified Chinese interfaces. It works with standard text fields across apps, and the prompt asks the model to follow the latest message’s language.

## Install and try

1. Install `ReplyDraft-1.0.0.apk` on Android 9 or newer. [GitHub Releases](../../releases/latest)
2. Open ReplyDraft. Enter your HTTPS API base URL, model ID, and API key for a provider that supports the OpenAI Responses API. Save and test the connection.
3. Enable ReplyDraft in Android keyboard settings. Copy a message, tap the chat input box, and select ReplyDraft in the input method picker.

Context supports up to eight items, including one PNG, JPEG, WebP, or GIF image up to 12 MiB. The app you copy from must put a readable image on the clipboard, and your model must accept images. ReplyDraft uses Android’s standard text input connection and excludes password fields.

## What leaves your phone

- ReplyDraft reads the clipboard when you choose **Add from clipboard** or **Generate from clipboard**. Staged items are held in memory for the input session.
- **Generate** sends the selected text and image to the API destination displayed in the input method. The connection test sends a short test prompt. Requests use `store: false`. Your provider’s data-handling terms still apply.
- Your API key is encrypted with Android Keystore. A new API base URL requires a new key.
- When Android ends the input session, ReplyDraft clears the staged context and discards any late reply.

## Build and verify

Use PowerShell, JDK 17 or newer, Android SDK Platform 35, and Android SDK Build Tools 35.0.1.

```powershell
pwsh -File .\Build.ps1 -Sdk 'C:\path\to\android-sdk'
```

The build writes `build/ReplyDraft-dev.apk`. To sign with your release keystore, use `-ReleaseKeystore` (alias `replydraft`) and `-OutFile`. Set `REPLYDRAFT_KEYSTORE_PASSWORD` in the build process. Keep your release keystore private and use the same key to sign future updates.

The author tried the release on an Android phone. On an Android 15 emulator, tests covered mixed text and image requests, draft insertion, discarding late replies when switching fields, and clearing old credentials when changing the API destination. The recording shows the English input method inside a test app, using a local mock API. [Emulator recording](docs/demo.mp4)

[MIT license](LICENSE).
