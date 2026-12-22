const { app, BrowserWindow, ipcMain, screen } = require('electron');
const path = require('node:path');

let controlWindow;
let overlayWindow;
let overlayEnabled = true;

function makeOverlay() {
  const display = screen.getPrimaryDisplay();
  overlayWindow = new BrowserWindow({
    x: display.bounds.x,
    y: display.bounds.y,
    width: display.bounds.width,
    height: display.bounds.height,
    transparent: true,
    frame: false,
    resizable: false,
    movable: false,
    hasShadow: false,
    focusable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    fullscreenable: false,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, nodeIntegration: false }
  });
  overlayWindow.setAlwaysOnTop(true, 'screen-saver');
  overlayWindow.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
  overlayWindow.setIgnoreMouseEvents(true);
  overlayWindow.loadFile('overlay.html');
  overlayWindow.once('ready-to-show', () => { if (overlayEnabled) overlayWindow.showInactive(); });
  overlayWindow.on('closed', () => { overlayWindow = null; });
}

function sendToOverlay(channel, payload) {
  if (overlayWindow && !overlayWindow.isDestroyed()) overlayWindow.webContents.send(channel, payload);
}

app.whenReady().then(() => {
  controlWindow = new BrowserWindow({
    width: 440, height: 720, minWidth: 380, minHeight: 620,
    title: 'Subtitle Overlay',
    backgroundColor: '#101114',
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, nodeIntegration: false }
  });
  controlWindow.loadFile('index.html');
  makeOverlay();
  app.on('activate', () => { if (BrowserWindow.getAllWindows().length === 0) { makeOverlay(); } });
});

ipcMain.on('subtitle-cues', (_event, cues) => sendToOverlay('subtitle-cues', cues));
ipcMain.on('subtitle-time', (_event, time) => sendToOverlay('subtitle-time', time));
ipcMain.on('subtitle-style', (_event, style) => sendToOverlay('subtitle-style', style));
ipcMain.on('overlay-visible', (_event, visible) => {
  overlayEnabled = !!visible;
  if (!overlayWindow) return;
  if (overlayEnabled) overlayWindow.showInactive(); else overlayWindow.hide();
});
ipcMain.on('overlay-display', (_event, displayId) => {
  const display = screen.getAllDisplays().find(item => String(item.id) === String(displayId)) || screen.getPrimaryDisplay();
  if (!overlayWindow) return;
  overlayWindow.setBounds(display.bounds);
  if (overlayEnabled) overlayWindow.showInactive();
});
ipcMain.handle('get-displays', () => screen.getAllDisplays().map((display, i) => ({ id: String(display.id), label: i === 0 ? `Main display (${display.size.width}×${display.size.height})` : `Display ${i + 1} (${display.size.width}×${display.size.height})` })));

app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });
