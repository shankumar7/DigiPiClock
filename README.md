# DigiPi Kiosk Clock

A highly-optimized, single-file production-ready digital clock web application designed for a 5-inch touchscreen (800x480 resolution) running on a Raspberry Pi in Chromium Kiosk Mode.

## Features

- **Single-File Architecture**: HTML, modern CSS, and vanilla JavaScript bundled into one easy-to-deploy `index.html` file. Zero build steps required.
- **Cyberpunk Aesthetic**: Features a futuristic, minimalist UI powered by the Orbitron font with crisp neon cyan glows.
- **Dynamic Wallpapers**: Preloads and smoothly crossfades high-resolution background images every 60 seconds (powered by Lorem Picsum). Retains the previous wallpaper gracefully if network access is lost.
- **Kiosk-Optimized**: Native text selection, touch callouts, scrollbars, and context menus are disabled to provide a seamless touch experience.
- **High Performance**: Uses `requestAnimationFrame` for a smooth clock tick with minimal DOM updates to conserve Raspberry Pi CPU/RAM.
- **Gesture Controls**: Includes a hidden double-tap gesture to skip to the next wallpaper and toggle full-screen mode.
- **Extensible UI**: A clean glassmorphism placeholder section is provided at the bottom for quick-action IoT touch controls (e.g., fan toggles, lights).

## Getting Started

1. **Download the File**: Clone this repository or download the `index.html` file directly.
2. **Open in Browser**: Simply double-click `index.html` to open it in any modern web browser.
3. **Deploy on Raspberry Pi**: Configure your Raspberry Pi to boot directly into Chromium Kiosk Mode and point it to the local `index.html` file.

### Recommended Chromium Kiosk Flags
To run this application on a Raspberry Pi seamlessly, launch Chromium with the following flags:
```bash
chromium-browser --kiosk --noerrdialogs --disable-infobars --incognito /path/to/DigiPiClock/index.html
```

## Customization
- **Wallpapers**: The wallpaper fetch URL is located in the `getWallpaperUrl()` JavaScript function. You can change the dimensions or image provider.
- **Colors**: Adjust the CSS variables in `:root` (`--primary-glow`, `--bg-color`, etc.) to easily change the color scheme.
- **IoT Controls**: Find the `<div id="controls-placeholder">` in the HTML to wire up your own touch actions via JavaScript event listeners.

## License
MIT License
