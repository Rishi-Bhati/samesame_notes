const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('samesameNative', {
  openFile: () => ipcRenderer.invoke('open-file'),
});
