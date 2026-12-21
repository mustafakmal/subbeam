const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('subtitleOverlay', {
  sendCues: cues => ipcRenderer.send('subtitle-cues', cues),
  sendTime: time => ipcRenderer.send('subtitle-time', time),
  sendStyle: style => ipcRenderer.send('subtitle-style', style),
  setVisible: visible => ipcRenderer.send('overlay-visible', visible),
  setDisplay: id => ipcRenderer.send('overlay-display', id),
  getDisplays: () => ipcRenderer.invoke('get-displays'),
  onCues: callback => ipcRenderer.on('subtitle-cues', (_event, value) => callback(value)),
  onTime: callback => ipcRenderer.on('subtitle-time', (_event, value) => callback(value)),
  onStyle: callback => ipcRenderer.on('subtitle-style', (_event, value) => callback(value))
});
