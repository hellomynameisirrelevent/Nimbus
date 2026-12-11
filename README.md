<div align="center">

# Nimbus

**Ask Claude about anything on your screen, from a little notch at the top of Windows.**

[**⬇ Download for Windows**](https://hellomynameisirrelevent.github.io/Nimbus/Nimbus-Setup.zip) &nbsp;·&nbsp; [Website](https://hellomynameisirrelevent.github.io/Nimbus/) &nbsp;·&nbsp; [.exe directly](https://hellomynameisirrelevent.github.io/Nimbus/Nimbus-Setup.exe)

<img src="docs/hero.jpg" alt="Nimbus open at the top of the screen, answering a question with a chart" width="100%">

</div>

## What it does

Nimbus sits in a small, Mac-style notch at the top of your screen and shows the time. Open it and ask anything: it can see what's on your screen and answers in a sentence or two.

| | |
|---|---|
| 🔍 **Ask about your screen** | "What does this error mean?", "summarise this page", "explain this chart" |
| 🎙️ **Talk to it** | Hold the shortcut and speak; let go and it answers |
| ⌨️ **Dictate anywhere** | Speak and your words are typed into whatever app you're in |
| ✉️ **Draft emails** | "Email Sarah that I'm running late" shows a draft; Send opens it in Gmail or Outlook |
| ✏️ **Rewrite highlighted text** | Highlight text in any app and say "make this politer" or "translate this" |
| 📸 **Screenshots** | "Copy my screen" or "save a screenshot of the chart", whole screen or one part |
| 🎵 **Music** | Shows what's playing in YouTube Music, Spotify or Apple Music, with play, pause and skip; the bars move with the sound |
| 📊 **Charts and drawings** | Turns numbers into bar or line charts and sketches quick pictures |
| 🧠 **Your choice of Claude** | Switch between Haiku, Sonnet and Opus 5.5 at any time |
| 🇰🇷 **English or 한국어** | The whole app switches language |

## Shortcuts

| Shortcut | What happens |
|---|---|
| **Ctrl + Space** (tap) | Opens a small text box to type a question |
| **Ctrl + Space** (hold) | Listens while you hold it, then asks |
| **Ctrl + Alt** (hold) | Dictates into the app you're using |
| **Esc** | Closes the dock |

You can change both shortcuts in Settings. Hovering over the notch also opens it.

## Install

1. [Download Nimbus-Setup.zip](https://hellomynameisirrelevent.github.io/Nimbus/Nimbus-Setup.zip), open it and run **Nimbus-Setup.exe**. If Windows warns you, choose **More info → Run anyway**.
2. It downloads the app and the voice model once (about 650 MB), then adds Nimbus to the Start menu and system tray. It starts with Windows from then on.
3. Paste in your Claude API key, which you can create at [console.anthropic.com](https://console.anthropic.com) under API keys.
4. Press **Ctrl + Space**.

**Needs:** Windows 10 or 11 and a Claude API key. There's no subscription; each question costs a fraction of a cent on Haiku and a little more on Sonnet or Opus. Settings shows what you've spent this month.

## Privacy

- Your API key and settings stay on your PC, encrypted by Windows.
- A screenshot is sent to Claude only when you ask a question.
- Speech is turned into text on your own PC using Parakeet V3 (the model [Handy](https://github.com/cjpais/Handy) uses), so your voice isn't uploaded.
- Emails are never sent on their own: you always press Send.

## Made with AI

Nimbus was designed and built with AI, using [Claude](https://claude.ai) by Anthropic. It runs on [Electron](https://www.electronjs.org) and uses [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) for speech and [uiohook-napi](https://github.com/SnosMe/uiohook-napi) for the keyboard shortcuts.
