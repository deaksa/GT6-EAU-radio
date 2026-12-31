import asyncio, io, json, sys, pathlib
from PIL import Image, ImageDraw
from playwright.async_api import async_playwright
ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = pathlib.Path(sys.argv[1]); OUT.mkdir(exist_ok=True, parents=True)
def logo(n):
    im = Image.new('RGBA', (240, 240), (0,0,0,0)); d = ImageDraw.Draw(im); h = sum(map(ord, n))
    c = [(200,40,60),(30,90,170),(240,160,20),(20,130,90)][h % 4]
    d.ellipse((10,10,230,230), fill=c); d.rectangle((60,105,180,135), fill='white')
    b = io.BytesIO(); im.save(b, 'PNG'); return b.getvalue()
async def serve(route):
    p = route.request.url.split('radio.local/')[1]
    if p.startswith('logos/'): return await route.fulfill(body=logo(p), content_type='image/png')
    f = ROOT/'assets'/p
    body = f.read_bytes()
    if p == 'app.js': body = (ROOT/'test/mock.js').read_bytes() + b'\nSCANTEST=1;\n' + body.replace(b"settle: 900, name: 2600, timeout: 15000", b"settle: 90, name: 200, timeout: 1500")
    t = {'html':'text/html','js':'text/javascript','css':'text/css','woff2':'font/woff2'}[p.split('.')[-1]]
    await route.fulfill(body=body, content_type=t+'; charset=utf-8')
SEED = [('Petőfi Rádió',9480,'la1.png'),('Kossuth Rádió',10770,'lb22.png'),('Music FM',8950,'lc.png'),('Retro Rádió',10330,'ld4.png'),
 ('Bartók Rádió',10530,''),('Tilos Rádió',9030,''),('Klubrádió',9290,''),('Jazzy',9090,'le.png'),('Sláger FM',10380,''),('Inforádió',9580,'lf.png'),('Rádió 1',9640,''),('Manna FM',9860,'')]
seed = json.dumps([dict(id=f's{i}',name=n,freq=f,band='FM',logo=l) for i,(n,f,l) in enumerate(SEED)])
fails = []
def ok(c, m): print(('ok   ' if c else 'FAIL ')+m); (None if c else fails.append(m))
async def main():
  async with async_playwright() as pw:
    b = await pw.chromium.launch()
    async def page(w,h,data,dpr=1):
        c = await b.new_context(viewport=dict(width=w,height=h), device_scale_factor=dpr, has_touch=True)
        await c.route('**/*', serve); await c.add_init_script(f"localStorage.p={json.dumps(data)}")
        p = await c.new_page(); p.on('pageerror', lambda e: ok(False, 'js error '+str(e))); 
        await p.goto('https://radio.local/index.html'); await p.wait_for_timeout(250); return p
    M = lambda p, e: p.evaluate(e)
    p = await page(1280,480,seed,1.5)
    await p.screenshot(path=OUT/'main-1920x720.png')
    ok(await p.inner_text('#nowName')=='Petőfi Rádió','saved name beats RDS')
    await p.click('.tile[data-id=s3]'); ok(await M(p,"M.calls.at(-1).join()")=='tunePreset,s3','tile tunes the preset')
    await p.wait_for_timeout(150); ok(await p.locator('.tile.on').count()==1,'active tile marked')
    # rename + reorder + frequency
    await p.click('#editBtn'); await p.click('.tile[data-id=s3]')
    await p.fill('#fName','Retró'); await p.fill('#fFreq','103,35'); await p.click('text=Earlier'); 
    await p.screenshot(path=OUT/'editor.png')
    await p.click('#sheet button:text-is("Save")')
    d = json.loads(await M(p,'M.files')); ok(d[2]['name']=='Retró' and d[2]['freq']==10335 and len(d)==12,'rename, retune and move persist')
    await p.click('.tile[data-id=s3]'); await p.fill('#fFreq','94.8'); await p.click('#sheet button:text-is("Save")')
    ok('already uses' in await p.inner_text('.err'),'duplicate frequency refused')
    await p.fill('#fFreq','120'); await p.click('#sheet button:text-is("Save")'); ok('87.5 to 108.0' in await p.inner_text('.err'),'out of range refused')
    # logo online
    await p.click('text=Find logo online'); await p.wait_for_timeout(200); await p.screenshot(path=OUT/'logos.png')
    ok(await p.locator('.results h3').all_inner_texts()==['Hungary','Other countries'],'own country comes first'); ok('Hungary' in await p.inner_text('.find option >> nth=0'),'found country is named')
    await p.select_option('.find select','CZ'); await p.wait_for_timeout(120); ok(await M(p,'M.calls.at(-1).join()')=='search,Retró,CZ,false' and (await p.locator('.results h3').all_inner_texts())[0]=='Czechia','picked country comes first')
    await p.select_option('.find select',''); await p.wait_for_timeout(120)
    await p.fill('#fFreq','1') if await p.locator('#fFreq').count() else None
    await p.click('.results button >> nth=0'); await p.wait_for_timeout(100)
    ok(await p.input_value('#fName')=='Retró','editor keeps typed text after logo search')
    await p.fill('#fFreq','103.3'); await p.click('#sheet button:text-is("Save")')
    ok(json.loads(await M(p,'M.files'))[2]['logo']=='lr1.png','online logo saved')
    await p.click('.tile[data-id=s4]'); await p.click('text=Choose a picture'); await p.wait_for_timeout(80); await p.click('#sheet button:text-is("Save")')
    ok(json.loads(await M(p,'M.files'))[4]['logo']=='lpick.png','picked picture saved')
    # delete + undo
    await p.click('.tile[data-id=s4]'); await p.click('text=Delete'); ok(len(json.loads(await M(p,'M.files')))==11,'delete')
    await p.click('text=Undo'); ok(len(json.loads(await M(p,'M.files')))==12,'undo delete'); await p.click('#editBtn')
    # storage failure keeps list
    await M(p,'M.full=1'); await p.click('#editBtn'); await p.click('.tile[data-id=s0]'); await p.fill('#fName','X'); await p.click('#sheet button:text-is("Save")')
    ok(await p.locator('#sheet').is_visible(),'failed save keeps editor open'); await M(p,'M.full=0;goBack();goBack()')
    # long press
    bx = await p.locator('.tile[data-id=s1]').bounding_box(); await p.mouse.move(bx['x']+50,bx['y']+40); await p.mouse.down(); await p.wait_for_timeout(750); await p.mouse.up()
    ok(await p.locator('#fName').count()==1 and await p.input_value('#fName')=='Kossuth Rádió','long press edits'); await M(p,'goBack()')
    # dial drag
    y=440; await p.mouse.move(300,y); await p.mouse.down(); await p.mouse.move(700,y,steps=5); n0=len(await M(p,'M.calls.filter(c=>c[0]=="tune")')); await p.mouse.up()
    c = await M(p,'M.calls.filter(c=>c[0]=="tune")'); ok(len(c)==n0+1 and c[-1][1]%10==0 and 9700<c[-1][1]<10000,f'dial tunes once on release {c[-1]}')
    # steps wrap, band
    await M(p,"M.s.freq=10800;onState({...M.s})"); await p.click('[data-act=stepUp]'); ok(await M(p,'M.calls.at(-1)[1]')==8750,'step wraps')
    await p.click('text="AM"'); await p.wait_for_timeout(150); ok(await p.inner_text('#freqNum')=='540','AM shown in kHz'); await p.screenshot(path=OUT/'am.png')
    await p.click('text="FM"'); await p.wait_for_timeout(100)
    # settings
    await p.click('[data-act=settings]'); await p.screenshot(path=OUT/'settings.png'); await p.click('text=Close')
    # save new
    await M(p,"Native.tune(9800,true)"); await p.wait_for_timeout(150); await p.click('#keep'); ok(await p.input_value('#fName')=='CIVIL','new station prefilled from RDS')
    await p.click('#sheet button:text-is("Save")'); ok(json.loads(await M(p,'M.files'))[-1]['name']=='CIVIL','new station saved')
    # empty + scan
    p = await page(1280,480,'[]',1.5); await p.screenshot(path=OUT/'empty.png'); await p.click('text=Scan for stations')
    await p.wait_for_selector('text=Tap a station to leave',timeout=15000); await p.screenshot(path=OUT/'scan.png')
    n = await p.locator('.found button').count(); ok(n==9,f'scan shows each station once ({n})'); ok('100.4, 107.7' in await p.inner_text('.found'),'two frequencies of one station are joined')
    await p.click('.found button >> nth=1'); await p.click('text=Add 8 stations'); await p.wait_for_timeout(120)
    d=json.loads(await M(p,'M.files')); ok(len(d)==8 and [x['alts'] for x in d if x['name']=='KOSSUTH']==[[10770]] and len({x['id'] for x in d})==8 and d[0]['name']=='MUSIC FM','scan adds chosen'); ok(await M(p,'M.calls.filter(c=>c[0]=="tune").at(-1)[1]')==9480,'returns to earlier station')
    await p.click('[data-act=scan]'); await p.wait_for_timeout(300); await M(p,'goBack()'); await p.wait_for_timeout(300); k=await M(p,'M.calls.length'); await p.wait_for_timeout(700); ok(await M(p,'M.calls.length')==k,'cancelled scan stops seeking')
    # RDS: one station on several frequencies
    dup=[dict(id='a',name='Kossuth',freq=10040,band='FM',logo='',rds='KOSSUTH'),dict(id='b',name='Retro',freq=10330,band='FM',logo='lz.png'),dict(id='c',name='Kossuth Pécs',freq=9530,band='FM',logo='lk.png',rds='Kossuth '),dict(id='d',name='retró',freq=9910,band='FM',logo='')]
    p = await page(1280,480,json.dumps(dup),1.5)
    await M(p,"M.s={...M.s,freq:8990,name:'KOSSUTH'};onState({...M.s})"); ok(await p.inner_text('#nowName')=='Kossuth' and await p.locator('.tile.on').count()==1,'known name on a new frequency is the saved station')
    await M(p,"M.s={...M.s,freq:9910,name:'KOSSUTH'};onState({...M.s})"); ok(await p.inner_text('#nowName')=='retró','unlearned preset keeps its frequency')
    await p.click('#editBtn'); await p.click('text=Merge 2 duplicates'); d=json.loads(await M(p,'M.files'))
    ok([(x['id'],x['freq'],x['alts'],x['logo']) for x in d]==[('a',10040,[9530],'lk.png'),('b',10330,[9910],'lz.png')],f'merge {d}')
    await p.click('text=Undo'); ok(len(json.loads(await M(p,'M.files')))==4,'merge undone'); await p.click('text=Merge 2 duplicates')
    await p.click('.tile[data-id=a]'); await p.fill('#fAlts','95,3 89.9'); await p.screenshot(path=OUT/'editor2.png'); await p.click('#sheet button:text-is("Save")')
    d=json.loads(await M(p,'M.files'))[0]; ok(d['alts']==[9530,8990] and d['rds']=='KOSSUTH','other frequencies edited by hand')
    await p.click('.tile[data-id=a]'); await p.fill('#fAlts','99.1'); await p.click('#sheet button:text-is("Save")'); ok('already uses 99.1' in await p.inner_text('.err'),'frequency of another station refused'); await M(p,'goBack()'); await p.click('#editBtn')
    await M(p,"onPresets([...JSON.parse(M.files),{id:'z',name:'Z',freq:9000,band:'FM',logo:''}])"); ok(await p.locator('.tile').count()==3,'learned stations appear')
    # internet stream
    await p.click('#editBtn'); await p.click('.tile[data-id=z]'); await p.fill('#fStream','radio.example/x'); await p.click('#sheet button:text-is("Save")'); ok('has to start' in await p.inner_text('.err'),'bad stream address refused')
    await p.fill('#fName','Radio 1'); await p.click('text="Find"'); await p.wait_for_timeout(150); await p.screenshot(path=OUT/'streams.png'); await p.click('.found button >> nth=0'); await p.wait_for_timeout(100)
    ok(await p.input_value('#fStream')=='https://s.example/0.mp3' and await p.locator('#edLogo img').count()==1,'picking a stream fills in address and logo')
    await p.click('text="Test"'); ok(await M(p,'M.calls.at(-1).join()')=='test,https://s.example/0.mp3','stream test'); await p.screenshot(path=OUT/'editor3.png')
    await p.click('#sheet button:text-is("Save")'); ok(await M(p,'M.calls.at(-1).join()')=='test,','saving ends the test'); await p.click('#editBtn')
    ok(json.loads(await M(p,'M.files'))[-1]['stream']=='https://s.example/0.mp3','stream saved')
    await p.click('.tile[data-id=z]'); await p.wait_for_timeout(120); await p.click('#online'); await p.wait_for_timeout(120); await p.screenshot(path=OUT/'online.png')
    ok(await p.inner_text('#freqNum')=='Online' and await p.inner_text('#nowName')=='Radio 1' and await p.inner_text('#nowSub')=='Internet stream' and await p.locator('.tile.on').count()==1,'streaming is shown')
    await p.click('text=Back to FM'); ok(await p.inner_text('#freqNum')=='90.0','back to FM'); await p.click('.tile[data-id=b]'); await p.wait_for_timeout(100); ok(not await p.locator('#online').is_visible(),'no stream, no button')
    # AF, TA, traffic, genre
    await p.click('#af'); ok(await p.get_attribute('#af','aria-pressed')=='true','AF toggles'); await p.click('#ta')
    await M(p,"M.s={...M.s,tp:true};onState({...M.s})"); await p.screenshot(path=OUT/'rds.png'); ok('Pop' in await p.inner_text('#nowSub') and 'Traffic news' in await p.inner_text('#nowSub'),'genre and traffic flag shown')
    n=await M(p,'M.calls.length'); await p.click('[data-act=scan]'); ok(await M(p,'M.s.ta')==False,'TA off during a scan'); await p.wait_for_timeout(200); await M(p,'goBack()'); ok(await M(p,'M.s.ta')==True,'TA back on after it')
    await M(p,"onState({...M.s,traffic:true})"); ok(await p.inner_text('#nowSub')=='Traffic announcement','announcement shown')
    await p.click('[data-act=settings]'); await p.screenshot(path=OUT/'settings.png'); await p.click('text="Jazz"'); ok(await M(p,'M.calls.at(-1).join()')=='genre,24','genre seek')
    # car display
    p = await page(1280,480,seed,1.5); await p.click('[data-act=settings]'); b1=p.locator('.block',has_text='Station name on the car'); await b1.locator('text="On"').click(); ok(await M(p,'M.calls.at(-1).join()')=='car,1' and await b1.locator('.on').inner_text()=='On','car text switch')
    await b1.scroll_into_view_if_needed(); await p.screenshot(path=OUT/'car.png'); await b1.locator('text=Report').click(); ok('CAN box version' in await p.inner_text('pre'),'car report'); await p.click('text="Back"'); ok(await p.locator('text=Tuner region').count()==1,'back to settings')
    p = await page(1280,480,seed,1.5); await M(p,"M.s={...M.s,toyota:true,carText:1};onState({...M.s})"); await p.click('[data-act=settings]'); b1=p.locator('.block',has_text='Station name on the car'); ok(await b1.locator('.on').inner_text()=='Text line','toyota ways'); await b1.locator('button',has_text='Instead of frequency').click(); ok(await M(p,'M.calls.at(-1).join()')=='car,2' and await b1.locator('.on').inner_text()=='Instead of frequency','frequency way'); await b1.scroll_into_view_if_needed(); await p.screenshot(path=OUT/'toyota.png')
    # station card
    p = await page(1280,480,seed,1.5); await p.click('[data-act=settings]'); b1=p.locator('.block',has_text='Show the station over'); await b1.locator('text=Allow over').click(); ok(await M(p,'M.calls.at(-1)[0]')=='overlay','asks for the permission'); await b1.scroll_into_view_if_needed(); await p.screenshot(path=OUT/'cards.png')
    await M(p,"M.s={...M.s,overlay:true};onState({...M.s})"); ok(await b1.locator('text=Allow over').count()==0,'button goes once allowed'); await b1.locator('text=Show it').click(); ok(await M(p,'M.calls.at(-1)[0]')=='sample','sample card')
    # in place of the stock radio
    p = await page(1280,480,seed,1.5); await p.click('[data-act=settings]'); b1=p.locator('.block',has_text='Use instead of'); b2=p.locator('.block',has_text='Carry on after')
    await p.screenshot(path=OUT/'stock.png'); await b1.locator('text="On"').click(); ok(await M(p,'M.calls.at(-1).join()')=='stock,true' and 'Testing' in await b1.inner_text() and await b1.locator('text="Off"').is_disabled(),'stock swap starts its test')
    await M(p,"M.s={...M.s,stock:'on'};onState({...M.s})"); ok(await b1.locator('.on').inner_text()=='On' and 'Testing' not in await b1.inner_text(),'swap confirmed')
    await M(p,"M.s={...M.s,stock:\"failed: the car didn't open GT6 EAU Radio\"};onState({...M.s})"); ok("didn't open" in await b1.inner_text() and await b1.locator('.on').inner_text()=='Off','failure explained'); await p.screenshot(path=OUT/'stock2.png')
    await b2.locator('text="Off"').click(); ok(await M(p,'M.calls.at(-1).join()')=='resume,false' and await b2.locator('text=Allow over').count()==0,'carry on can be turned off')
    await b2.locator('text=Start log').click(); ok('contact off' in await p.inner_text('pre'),'start log'); await p.screenshot(path=OUT/'startlog.png'); await p.click('text="Back"'); ok(await b2.count()==1,'back from the start log'); await b2.scroll_into_view_if_needed(); await p.screenshot(path=OUT/'carryon.png')
    # automatic logos
    c = await b.new_context(viewport=dict(width=1280,height=480), device_scale_factor=1.5); await c.route('**/*', serve)
    au=[dict(id='a',name='Kossuth',freq=10040,band='FM',logo=''),dict(id='b',name='Retro',freq=10330,band='FM',logo='lmine.png'),dict(id='c',name='Unknown one',freq=9530,band='FM',logo=''),dict(id='d',name='',rds='TILOS',freq=9030,band='FM',logo=''),dict(id='e',name='Jazzy',freq=9090,band='FM',logo='',noLogo=True)]
    await c.add_init_script(f"localStorage.auto='1';localStorage.p={json.dumps(json.dumps(au))}"); p = await c.new_page(); p.on('pageerror', lambda e: ok(False,'js error '+str(e)))
    await p.goto('https://radio.local/index.html'); await p.wait_for_timeout(600)
    F=lambda: M(p,"JSON.parse(M.files).map(x=>x.logo).join()"); ok(await F()=='lautokossuth.png,lmine.png,,lautotilos.png,',f'missing logos filled, own and removed ones left {await F()}')
    n=await M(p,"M.calls.filter(c=>c[0]=='auto').length"); ok(n==3,f'each station asked once ({n})')
    await p.click('#editBtn'); await p.click('.tile[data-id=a]'); ok(await p.locator('text=Picked automatically').is_visible(),'automatic pick is labelled')
    await p.fill('#fName','Bartók'); await p.press('#fName','Tab'); await p.wait_for_timeout(120); await p.screenshot(path=OUT/'auto.png'); await p.click('#sheet button:text-is("Save")'); ok((await F()).startswith('lautobartok.png'),'guess follows a new name')
    await p.click('.tile[data-id=a]'); await p.click('text=Remove logo'); await p.click('#sheet button:text-is("Save")'); await p.wait_for_timeout(150); ok((await F()).startswith(',lmine'),'removed logo stays removed')
    await p.click('.tile[data-id=b]'); await p.fill('#fName','Other'); await p.press('#fName','Tab'); await p.wait_for_timeout(120); await p.click('#sheet button:text-is("Save")'); ok('lmine.png' in await F(),'chosen logo survives a rename')
    await p.click('#editBtn'); await M(p,'Native.tune(9800,true)'); await p.wait_for_timeout(150); await p.click('#keep'); await p.wait_for_timeout(150); ok(await p.locator('#edLogo img').count()==1,'new station gets a logo in the editor'); await p.click('#sheet button:text-is("Save")'); ok((await F()).endswith('lautocivil.png'),'and keeps it')
    # error states
    await M(p,"onState({ready:false,playing:false,freq:0,band:'FM',name:'',stereo:false,rds:false,zone:-1,error:'no-gateway'})"); await p.screenshot(path=OUT/'notuner.png'); ok('No tuner' in await p.inner_text('#nowSub'),'missing tuner explained')
    for w,h in ((1280,720),(1024,600),(1333,800)):
        p = await page(w,h,seed); await p.screenshot(path=OUT/f'main-{w}x{h}.png')
        o = await M(p,"[...document.querySelectorAll('#now *,#list header *')].filter(e=>{const r=e.getBoundingClientRect();return r.width&&(r.right>innerWidth+1||r.bottom>document.querySelector('#dial').getBoundingClientRect().top+1)}).length"); o+=await M(p,"(()=>{const h=document.querySelector('#list header');return h.scrollWidth>h.clientWidth+1?1:0})()"); ok(o==0,f'nothing clipped at {w}x{h}')
    await b.close()
  print('FAILED' if fails else 'ALL PASSED', len(fails)); sys.exit(bool(fails))
asyncio.run(main())
