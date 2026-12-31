// A pretend tuner for the browser: stations with RDS names, seek with intermediate steps, wrap-round.
(() => {
  const FM = {8950:'MUSIC FM', 9030:'TILOS', 9200:'KLUB', 9480:'PETOFI', 9590:'', 9800:'CIVIL', 10040:'KOSSUTH', 10330:'RETRO', 10530:'BARTOK', 10770:'KOSSUTH'};
  const M = window.M = {auto: !!localStorage.auto, calls: [], files: localStorage.p || '[]', s: {ready:true,playing:true,freq:9480,band:'FM',name:'PETOFI',stereo:true,rds:true,zone:0,error:'',af:false,ta:false,tp:false,traffic:false,genre:10,follow:true,hunting:false,online:false,onId:'',stream:'',streams:true,cards:true,overlay:false,autoResume:true,stock:'off'}, t:0};
  const G = {radio:28,music:28,btMusic:20,usb:28,aux:-1,other:28,dsp:80};
  M.lab = {ready:true,main:3,start:3,muted:false,mode:1,gains:{...G},normal:{...G},echo:42,popup:1,can:-1,gps:-1,gpsOn:false,stream:'14/15',error:'',log:['opened, main 3, mode 1']};
  M.v = {quiet: 0, speed: 0, location: 'no', running: false, main: 3, level: -18, connected: true, kmh: 42, can: 41, call: false};
  const push = () => window.onState({...M.s});
  const land = f => { M.s = {...M.s, freq:f, name:''}; push(); clearTimeout(M.t); M.t = setTimeout(() => { M.s = {...M.s, name: FM[f] || '', stereo: f in FM}; push(); }, 60); };
  const log = (n, r) => (...a) => { M.calls.push([n, ...a]); return r && r(...a); };
  window.Native = {
    pageReady: () => setTimeout(push), loadPresets: () => M.files,
    savePresets: log('save', j => { M.files = j; return !M.full; }),
    stockPresets: () => JSON.stringify([{freq:8750,band:'FM'},{freq:9480,band:'FM'},{freq:540,band:'AM'}]),
    tune: log('tune', (f, fm) => { M.s.band = fm ? 'FM':'AM'; land(f); }),
    tunePreset: log('tunePreset', id => { const p = JSON.parse(M.files).find(x => x.id === id); M.s.band = p.band; land(p.freq); }),
    rdsKey: log('rdsKey', t => { const k = t ? 'ta' : 'af'; M.s = {...M.s, [k]: !M.s[k]}; push(); }), genreSeek: log('genre'), setFollow: log('follow'),
    seek: log('seek', up => {
      const k = Object.keys(FM).map(Number); const cur = M.s.freq;
      const to = up ? (k.find(f => f > cur) ?? k[0]) : ([...k].reverse().find(f => f < cur) ?? k[k.length-1]);
      setTimeout(() => { M.s = {...M.s, freq: cur + 10, name:''}; push(); }, 10); setTimeout(() => land(to), 30); }),
    band: log('band', fm => { M.s.band = fm ? 'FM':'AM'; land(fm ? 9480 : 540); }),
    toggle: log('toggle', () => { M.s.playing = !M.s.playing; push(); }),
    askLocation: log('loc'), share: log('share'),
    setZone: log('zone'), pickLogo: log('pick', () => setTimeout(() => onLogo({file:'lpick.png'}), 20)),
    logoCountry: () => M.country || '', setLogoCountry: log('country', c => { M.country = c; }),
    listenOnline: log('online', id => { M.s = {...M.s, online: true, onId: id, stream: 'connecting'}; push(); setTimeout(() => { M.s.stream = 'playing'; push(); }, 50); }),
    backToFm: log('fm', () => { M.s = {...M.s, online: false, onId: '', stream: ''}; push(); }),
    testStream: log('test', u => { M.s = {...M.s, online: !!u, onId: '', stream: u ? 'playing' : ''}; push(); }), setStreams: log('streams'), setAutoResume: log('resume'), replaceStock: log('stock', v => { M.s.stock = v ? 'testing' : 'off'; push(); }), setCards: log('cards'), showSampleCard: log('sample'), askOverlay: log('overlay'), setCarText: log('car', v => { M.s.carText = v; push(); }), carReport: () => 'CAN box version: X1', startReport: () => 'Carry on: true\n12-31 08:00:00  contact off, was playing: true',
    searchStations: log('search', (q, c, str) => setTimeout(() => window.onSearch(M.offline ? null : {country: c || 'HU', list: [['Rádió 1','HU'],['Rádió 1 Győr','HU'],['BBC Radio 1','GB'],['Radio 1','NL'],['Radio 1','CZ']].map(([name, country], i) => ({name, country, url: i === 1 ? '' : 'logos/r'+i+'.png', stream: 'https://s.example/'+i+'.mp3', codec: i ? 'MP3' : 'AAC+', bitrate: i ? 128 : 0})).filter(x => str || x.url)}), 20)),
    hasLocation: () => true,
    autoLogos: () => M.auto || false, setAutoLogos: log('setAuto', v => { M.auto = v; }),
    autoLogo: log('auto', (id, n, r) => setTimeout(() => onAutoLogo({id, file: /unknown/i.test(n) || M.offline ? '' : 'lauto' + stationKey(n || r).toLowerCase() + '.png', offline: !!M.offline}), 20)),
    downloadLogo: log('dl', () => setTimeout(() => onLogo({file:'lr1.png'}), 20)),
  };
})();
