'use strict';
(() => {
  const $ = selector => document.querySelector(selector);
  const icons = {
    user:'<circle cx="12" cy="8" r="3.5"/><path d="M4 21a8 8 0 0 1 16 0"/>',
    bag:'<path d="M4 8h16l1 13H3L4 8Z M8 9V6a4 4 0 0 1 8 0v3"/>',
    search:'<circle cx="10.5" cy="10.5" r="6.5"/><path d="m16 16 5 5"/>'
  };
  document.querySelectorAll('[data-icon]').forEach(icon => {
    icon.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true">'+icons[icon.dataset.icon]+'</svg>';
  });
  const esc = value => String(value ?? '').replace(/[&<>"']/g, char => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
  const money = n => new Intl.NumberFormat('ru-BY',{style:'currency',currency:'BYN',maximumFractionDigits:2,minimumFractionDigits:0}).format(n);
  const statuses = {NEW:'В обработке',CONFIRMED:'В обработке',PAID:'Выдан и оплачен',DEBT:'Выдан в долг',CANCELLED:'Отменён',READY:'Готов к выдаче',DONE:'Получен'};
  const itemsById = new Map();
  let user = null, toastTimer, checkoutBusy = false, catalogSequence = 0, brandSequence = 0, searchTimer;
  function read(key, fallback) {
    try {return JSON.parse(localStorage.getItem(key)) ?? fallback;} catch {return fallback;}
  }
  function write(key, value) { try {localStorage.setItem(key,JSON.stringify(value));} catch {} }
  let cart = read('vsg-cart', {});
  if (typeof cart !== 'object' || Array.isArray(cart)) cart = {};
  Object.keys(cart).forEach(key => {if(!Number.isSafeInteger(cart[key]) || cart[key]<1) delete cart[key];});
  async function api(path, method='GET', data) {
    const options = {method, credentials:'same-origin'};
    if(method!=='GET') {options.headers={'Content-Type':'application/json','X-VSG-Request':'1'};options.body=JSON.stringify(data??{});}
    let res;
    try {res = await fetch('/api/'+path, options);} catch {throw new Error('Не удалось подключиться. Проверьте интернет и повторите попытку.');}
    const raw = await res.text();
    let parsed;
    try {parsed = raw ? JSON.parse(raw) : null;} catch {throw new Error('Сервис временно недоступен. Попробуйте ещё раз.');}
    if(!res.ok) {const error=new Error(parsed?.message || 'Не удалось выполнить запрос.');error.status=res.status;throw error;}
    return parsed;
  }
  function toast(message) {$('#notice').textContent=message;clearTimeout(toastTimer);toastTimer=setTimeout(()=>$('#notice').textContent='',2600);}
  const params = new URLSearchParams(location.search);
  const page = params.get('page');
  const defaultCategory='Жидкости';
  let activeCategory=params.get('category')??defaultCategory, activeBrand=params.get('brand')||'';
  let activeStrength=activeCategory===defaultCategory?params.get('strength')||'':'';
  let strengthSequence=0;
  let slice=Math.max(0,Math.min(1000000,Number.parseInt(params.get('p'),10)||0));
  const pageSize = 24;
  function go(name, extra = {}) {
    location.assign('/?' + new URLSearchParams({page:name,...extra}));
  }
  function show(title,html) {
    document.title = title+' · VSG';
    $('#page-title').textContent=title;
    $('#page-body').innerHTML=html;
  }
  function err(message) {const box=$('#page-body .error');if(box) box.textContent=message;else toast(message);}
  const errorBox='<div class="error" role="alert"></div>';
  const productById = id => itemsById.get(String(id));
  function remember(p){itemsById.set(String(p.id),p);return p;}
  async function getProduct(id){if(!/^[1-9][0-9]*$/.test(String(id))) return null;try{return remember(await api('products/'+id));}catch(e){if(e.status===404)return null;throw e;}}
  async function loadBasket(){
    const ids=Object.keys(cart);
    for(let i=0;i<ids.length;i+=8) await Promise.all(ids.slice(i,i+8).map(getProduct));
  }
  function count(){ $('#bagcount').textContent=Object.values(cart).reduce((a,b)=>a+b,0); }
  function setQuantity(id,n) {
    if(checkoutBusy) return;
    const p=productById(id);
    if(n < 1) delete cart[id];
    else if(!p?.inStock || n>99) {toast('Не удалось увеличить количество');return;}
    else cart[id]=n;
    write('vsg-cart',cart);count();
  }
  function art(p) {
    if (p.hasPhoto) return '<div class="visual"><img class="product-photo" loading="lazy" alt="'+esc(p.name)+'" src="/api/products/'+Number(p.id)+'/photo"></div>';
    const remotePhoto = typeof p.imageUrl === 'string' && p.imageUrl.startsWith('https://')
      ? '<img class="product-photo" loading="lazy" referrerpolicy="no-referrer" alt="'+esc(p.name)+'" src="'+esc(p.imageUrl)+'">'
      : '';
    const type = p.category==='Картриджи'?'pod':p.category==='Аксессуары'?'case':p.category==='Жидкости'?'bottle':p.category==='Испарители'?'coil':'';
    const color=/^#[\da-f]{6}$/i.test(p.color)?p.color:'#83928a';
    return '<div class="visual" aria-hidden="true" style="--metal:'+color+'"><div class="device '+type+'"><div class="tip"></div><div class="shell"><div class="display"></div><b>VSG</b></div></div>'+remotePhoto+'</div>';
  }
  async function showcase(){
    const data=await api('products?'+new URLSearchParams({category:defaultCategory,size:24}));
    const available=data.items.filter(p=>p.category===defaultCategory && p.inStock);
    const hasPhoto=p=>p.hasPhoto || p.imageUrl?.startsWith('https://');
    const photographed=available.filter(hasPhoto);
    const slides=(photographed.length>=2?photographed:[...photographed,...available.filter(p=>!hasPhoto(p))]).slice(0,5);
    if(!slides.length)return;
    const carousel=$('#showcase');
    const slide=$('#showcase-slide');
    const toggle=$('#showcase-toggle');
    const reducedMotion=window.matchMedia('(prefers-reduced-motion: reduce)');
    const canHover=window.matchMedia('(hover: hover)');
    let playing=!reducedMotion.matches;
    let current=0;
    let timer;
    function render(){
      const p=slides[current];
      slide.innerHTML='<a class="showcase-product" href="/?page=product&amp;id='+Number(p.id)+'">'+
        '<div class="showcase-info"><span class="productbrand">'+esc(p.brand||p.category)+'</span><h2>'+esc(p.name)+'</h2>'+
        '<strong>'+money(p.price)+'</strong><span class="showcase-link">Смотреть товар <span aria-hidden="true">↗</span></span></div>'+art(p)+'</a>';
      $('#showcase-count').textContent=(current+1)+' / '+slides.length;
    }
    function step(delta){current=(current+slides.length+delta)%slides.length;render();}
    function schedule(){
      clearTimeout(timer);
      if(slides.length<2 || !playing || document.hidden ||
        carousel.matches(':focus-within') || (canHover.matches && carousel.matches(':hover'))) return;
      timer=setTimeout(()=>{step(1);schedule();},5000);
    }
    function setPlaying(value){
      playing=value;
      toggle.textContent=playing?'Пауза':'Автопоказ';
      toggle.setAttribute('aria-label',playing?'Приостановить автопоказ':'Возобновить автопоказ');
      slide.setAttribute('aria-live',playing?'off':'polite');
      schedule();
    }
    function manualStep(delta){
      setPlaying(false);
      step(delta);
    }
    $('#showcase-prev').onclick=()=>manualStep(-1);
    $('#showcase-next').onclick=()=>manualStep(1);
    toggle.onclick=()=>setPlaying(!playing);
    carousel.addEventListener('mouseenter',schedule);
    carousel.addEventListener('mouseleave',schedule);
    carousel.addEventListener('focusin',schedule);
    carousel.addEventListener('focusout',()=>setTimeout(schedule,0));
    document.addEventListener('visibilitychange',schedule);
    reducedMotion.addEventListener?.('change',event=>{if(event.matches)setPlaying(false);});
    $('#showcase-controls').hidden=slides.length<2;
    carousel.hidden=false;
    render();
    setPlaying(playing);
  }
  function stock(p){
    if(user?.role!=='ADMIN'||!Number.isFinite(p.stock)) return '';
    return '<span class="staff-stock">Остаток '+esc(p.stock)+' шт.</span>';
  }
  function attributes(p) {
    const variantLabel=['Жидкости','Одноразки'].includes(p.category)?'Вкус':p.category==='Под-системы'?'Цвет':'Вариант';
    return [[p.flavor,variantLabel],[Number(p.strength)>0 ? Number(p.strength) : '', 'Крепость']]
      .filter(([value])=>value).map(([value,label])=>'<span class="attribute"><span>'+label+'</span> '+esc(value)+'</span>').join('');
  }
  function pageControls(current,total,size){
    const pages=Math.ceil(total/size);
    if(pages<=1)return '';
    const fragment=(index,label)=>'<button data-slice="'+index+'" '+(index===current?'aria-current="page"':'')+'>'+label+'</button>';
    const numbers=[...new Set([0,current-1,current,current+1,pages-1])].filter(n=>n>=0&&n<pages).sort((a,b)=>a-b);
    return numbers.map((n,i)=>(i&&n>numbers[i-1]+1?'<span>…</span>':'')+fragment(n,n+1)).join('');
  }
  async function brands(){
    const sequence=++brandSequence;
    const arr=await api('brands?'+new URLSearchParams({category:activeCategory}));
    if(sequence!==brandSequence)return;
    const el=$('#brand-select');
    el.innerHTML='<option value="">Все бренды</option>'+arr.map(b=>'<option value="'+esc(b)+'">'+esc(b)+'</option>').join('');
    el.value=activeBrand;$('#brand-filter').hidden=arr.length===0;
  }
  async function strengths(){
    const seq=++strengthSequence;
    const label=$('#strength-filter'), select=$('#strength-select');
    label.hidden=activeCategory!==defaultCategory;
    if(label.hidden)return;
    const values=await api('strengths?'+new URLSearchParams({category:activeCategory}));
    if(seq!==strengthSequence)return;
    select.replaceChildren(new Option('Любая крепость',''),...values.map(n=>new Option(String(n).replace('.',','),String(n))));
    if(activeStrength&&!values.some(n=>String(n)===activeStrength)){
      select.add(new Option(activeStrength.replace('.',','),activeStrength));
    }
    select.value=activeStrength;
  }
  async function categories(){
    const arr=await api('categories');
    $('#filters').innerHTML=['',defaultCategory,...arr.filter(c=>c!==defaultCategory)].map(c=>'<button data-filter="'+esc(c)+'" aria-pressed="'+(activeCategory===c)+'">'+esc(c||'Все категории')+'</button>').join('');
  }
  function queryState(){
    const q=new URLSearchParams();
    for(const [key,value] of Object.entries({category:activeCategory===defaultCategory?'':activeCategory,brand:activeBrand,strength:activeStrength,q:$('#search').value.trim(),sort:$('#sort').value==='new'?'':$('#sort').value,p:slice||''}))if(value)q.set(key,value);
    if(activeCategory==='')q.set('category','');
    history.replaceState(null,'',q.size?'/?'+q:'/');
  }
  function renderProducts(list){
    $('#products').innerHTML=list.map(p=>{
      const url='/?page=product&amp;id='+Number(p.id);
      return '<article class="card"><a class="photo-link" href="'+url+'" aria-label="Подробнее о '+esc(p.name)+'">'+art(p)+stock(p)+'</a><div class="cardbody"><span class="productbrand">'+esc(p.brand||p.category)+'</span><h3><a href="'+url+'">'+esc(p.name)+'</a></h3><div class="specs">'+attributes(p)+'</div><div class="buyrow"><b class="price">'+money(p.price)+'</b><button class="add" data-add="'+Number(p.id)+'" '+(p.inStock?'':'disabled')+' aria-label="'+(p.inStock?'Добавить '+esc(p.name)+' в корзину':'Товар недоступен')+'">'+(p.inStock?'<i>'+cartIcon()+'</i>':'Нет в наличии')+'</button></div></div></article>';
    }).join('');
  }
  function cartIcon(){return '<svg viewBox="0 0 24 24" aria-hidden="true">'+icons.bag+'</svg>';}
  async function loadProducts(){
    const seq=++catalogSequence;
    const q=new URLSearchParams({page:slice,size:pageSize,q:$('#search').value.trim(),category:activeCategory,brand:activeBrand,sort:$('#sort').value});
    if(activeStrength)q.set('strength',activeStrength);
    $('#catalog-status').textContent='Загрузка…';$('#category-title').textContent=activeCategory||'Все товары';
    $('#products').setAttribute('aria-busy','true');$('#pagination').replaceChildren();queryState();
    try{
      const data=await api('products?'+q);
      if(seq!==catalogSequence)return;
      if(slice>0&&!data.items.length){slice=0;return loadProducts();}
      itemsById.clear();data.items.forEach(remember);renderProducts(data.items);
      $('#catalog-status').textContent='';
      if(!data.items.length)$('#products').innerHTML='<div class="empty-results"><h3>Товаров не найдено</h3><p>Попробуйте изменить поиск или фильтры.</p><a class="outline" href="/">Сбросить фильтры</a></div>';
      const previous=slice>0?'<button data-slice="'+(slice-1)+'">Назад</button>':'';
      const next=data.hasNext?'<button data-slice="'+(slice+1)+'">Показать больше</button>':'';
      $('#pagination').innerHTML=previous+next;
    }catch(e){if(seq!==catalogSequence)return;$('#products').replaceChildren();$('#pagination').replaceChildren();$('#catalog-status').innerHTML=esc(e.message)+' <button class="textbtn" id="reload">Повторить</button>';$('#reload').onclick=loadProducts;}
    finally{if(seq===catalogSequence)$('#products').removeAttribute('aria-busy');}
  }
  async function details(id){
    const p=await getProduct(id);if(!p)return show('Товар не найден','<a href="/">Вернуться в каталог</a>');
    show(p.name,'<div class="product-layout"><div class="photo-link">'+art(p)+stock(p)+'</div><div class="product-info"><span class="productbrand">'+esc(p.brand||p.category)+'</span><p>'+esc(p.category)+'</p><div class="specs">'+attributes(p)+'</div><p class="description">'+esc(p.description)+'</p><span class="small">'+(p.inStock?'В наличии':'Нет в наличии')+'</span><b class="price">'+money(p.price)+'</b><button data-add="'+p.id+'" class="primary" '+(p.inStock?'':'disabled')+'>'+(p.inStock?'Добавить в корзину':'Нет в наличии')+'</button></div></div>');
  }
  function updateUser(u){user=u;$('#profile span').textContent=u?'Кабинет':'Войти';}
  function auth(){
    const next=nextPage();
    const keepNext=new URLSearchParams({next});
    const telegramError=params.get('telegram');
    const error=telegramError==='unavailable'?'Вход через Telegram пока недоступен.':
      telegramError==='expired'?'Сессия входа истекла или открылась в другом браузере. Начните вход заново.':
      telegramError==='failed'?'Не удалось войти через Telegram. Попробуйте ещё раз.':'';
    show('Вход', '<div class="panelstack"><a class="primary" href="/api/auth/telegram?'+keepNext+'">Войти через Telegram</a>'+
      '<div class="error" role="alert">'+esc(error)+'</div><details><summary>Вход для администратора</summary>'+
      '<form id="authform"><label>Электронная почта<input type="email" name="email" required maxlength="254" autocomplete="username"></label>'+
      '<label>Пароль<input name="password" type="password" required autocomplete="current-password"></label>'+
      '<div class="error" role="alert"></div><button class="primary">Войти</button></form></details></div>');
    $('#authform').onsubmit=async e=>{e.preventDefault();const form=e.currentTarget;const btn=form.querySelector('button');btn.disabled=true;
      try{updateUser(await api('login','POST',Object.fromEntries(new FormData(form))));location.replace('/?page='+next);}
      catch(ex){form.querySelector('.error').textContent=ex.message;}finally{btn.disabled=false;}
    };
  }
  function account(){
    if(!user) return go('login',{next:'account'});
    const isAdmin=user.role==='ADMIN';
    const initials=user.name.trim().split(/\s+/).slice(0,2).map(part=>[...part][0]).join('').toUpperCase();
    const profileRows=[
      ['Имя',user.name],
      ['Роль',isAdmin?'Администратор':'Покупатель'],
      ['Telegram',user.telegramUsername?'@'+user.telegramUsername:'Имя пользователя не указано'],
      ...(user.email?[['Электронная почта',user.email]]:[])
    ];
    const rows=profileRows.map(([label,value])=>`<div><dt>${esc(label)}</dt><dd>${esc(value)}</dd></div>`).join('');
    show('Личный кабинет',`
      <div class="account-layout">
        <section class="account-profile" aria-labelledby="profile-title">
          <div class="account-heading">
            <span class="account-avatar" aria-hidden="true">${esc(initials)}</span>
            <h2 id="profile-title">Личные данные</h2>
          </div>
          <dl class="profile-data">${rows}</dl>
        </section>
        <section class="account-links" aria-labelledby="account-actions-title">
          <h2 id="account-actions-title">Действия</h2>
          <a class="account-link" href="/?page=orders"><div><strong>Мои заказы</strong><small>История покупок и статусы</small></div><span aria-hidden="true">→</span></a>
          ${isAdmin?'<a class="account-link" href="/?page=staff"><div><strong>Управление магазином</strong><small>Заказы, каталог и пользователи</small></div><span aria-hidden="true">→</span></a>':''}
          <button type="button" class="textbtn" id="signout">Выйти из аккаунта</button>
          ${errorBox}
        </section>
      </div>`);
    $('#signout').onclick=async event=>{
      const button=event.currentTarget;
      button.disabled=true;
      err('');
      try{await api('logout','POST');updateUser(null);location.replace('/');}
      catch(e){err(e.message);button.disabled=false;}
    };
  }
  async function historyView(){
    if(!user)return go('login',{next:'orders'});
    const data=await api('orders?'+new URLSearchParams({page:slice,size:12}));
    const last=Math.max(0,Math.ceil(data.total/12)-1);
    if(slice>last){slice=last;return historyView();}
    const orderRows = data.items.map(o=>'<a class="orderrow line" data-order-status="'+esc(o.status)+'" href="/?page=order&amp;id='+Number(o.id)+'"><div><b>Заказ №'+esc(o.id)+'</b><small>'+esc(new Date(o.createdAt).toLocaleDateString('ru-BY'))+'</small></div><div class="order-summary"><span class="order-status">'+esc(statuses[o.status]||o.status)+'</span><b>'+money(o.total)+'</b></div></a>').join('');
    show('Мои заказы',data.total?'<div class="panelstack">'+orderRows+'</div><div class="pagination">'+pageControls(slice,data.total,12)+'</div>':'<p>У вас пока нет заказов.</p><a class="primary" href="/">Перейти в каталог</a>');
  }
  const pickupDate = new Intl.DateTimeFormat('ru-BY',{dateStyle:'medium',timeStyle:'short',timeZone:'Europe/Minsk'});
  async function orderView(){
    if(!user)return go('login',{next:'orders'});
    const id=Number(params.get('id'));if(!Number.isSafeInteger(id)||id<1)return show('Заказ не найден','');
    const o=await api('orders/'+id);
    const lines=o.items.map(i=>'<div class="orderline line"><span>'+esc(i.name)+' × '+esc(i.quantity)+'</span><b>'+money(i.price*i.quantity)+'</b></div>').join('');
    show('Заказ №'+o.id,'<div class="panelstack"><div class="line"><span class="order-status">'+esc(statuses[o.status]||o.status)+'</span><span class="small">'+esc(new Date(o.createdAt).toLocaleString('ru-BY'))+'</span></div>'+(o.pickupAt?'<div class="line"><span>Самовывоз (Минск)</span><b>'+esc(pickupDate.format(new Date(o.pickupAt)))+'</b></div>':'')+lines+'<div class="line"><b>Итого</b><b class="price">'+money(o.total)+'</b></div>'+(o.status==='DEBT'?'<div class="debt">К погашению: '+money(o.total)+'</div>':'')+'<a class="textbtn" href="/?page=orders">Все заказы</a></div>');
  }
  function basket(){
    const entries=Object.entries(cart);
    if(!entries.length){show('Корзина','<p>Корзина пока пуста.</p><button class="primary" data-browse>Перейти в каталог</button>');return;}
    let sum=0,valid=true;
    const lines=entries.map(([id,q])=>{const p=productById(id);sum+=(p?.price||0)*q;
      if(!p?.inStock)valid=false;
      return '<div class="cartitem"><div class="line"><b>'+esc(p?.name||'Товар недоступен')+'</b><span>'+money((p?.price||0)*q)+'</span></div><div class="line"><div class="step"><button data-dec="'+esc(id)+'" aria-label="Уменьшить количество">−</button><span>'+q+'</span><button data-inc="'+esc(id)+'" aria-label="Увеличить количество" '+(p?.inStock&&q<99?'':'disabled')+'>+</button></div><button data-remove="'+esc(id)+'" class="textbtn">Удалить</button></div>'+(p?.inStock?'':'<p class="error">Товар недоступен. Удалите его из корзины.</p>')+'</div>';}).join('');
    show('Корзина','<div class="panelstack">'+lines+'<div class="line"><b>Итого</b><b class="price">'+money(sum)+'</b></div><button class="primary" id="start-order" '+(valid?'':'disabled')+'>Перейти к оформлению</button></div>');
    $('#start-order').onclick=()=>go('checkout');
  }
  function checkout(){
    if(!user)return go('login',{next:'checkout'});
    const key='vsg-checkout-'+user.id;
    const draft=read(key,{});
    show('Оформление заказа','<form id="checkout"><label>Желаемая дата и время самовывоза <small>По Минску</small><input type="datetime-local" name="pickupAt" required value="'+esc(draft.pickupAt||'')+'"></label><label>Комментарий к заказу<textarea name="comment" maxlength="1000" rows="2">'+esc(draft.comment||'')+'</textarea></label><label class="check"><input type="checkbox" required>Мне исполнилось 18 лет</label>'+errorBox+'<button class="primary">Оформить заказ · '+money(Object.entries(cart).reduce((s,[id,q])=>s+(productById(id)?.price||0)*q,0))+'</button></form>');
    $('#checkout').onsubmit=async e=>{
      e.preventDefault();if(checkoutBusy)return;
      const form=e.currentTarget, btn=form.querySelector('button'), fields=Object.fromEntries(new FormData(form));
      const items=Object.entries(cart).map(([id,quantity])=>({productId:Number(id),quantity}));
      const signature=JSON.stringify([items,fields.comment,fields.pickupAt]);
      const stored=read(key,{}),requestId=stored.signature===signature?stored.requestId:crypto.randomUUID();
      write(key,{...fields,signature,requestId});checkoutBusy=true;btn.disabled=true;
      try{const order=await api('orders','POST',{items,...fields,requestId});
        cart={};write('vsg-cart',cart);write(key,{});count();
        location.replace('/?page=orders&created='+encodeURIComponent(order.id));
      }catch(ex){err(ex.message);}finally{checkoutBusy=false;btn.disabled=false;}
    };
  }
  document.addEventListener('error', event => {
    if (event.target.matches?.('img.product-photo')) event.target.remove();
  }, true);
  document.addEventListener('click',e=>{
    const b=e.target.closest('button');if(!b)return;
    if(b.hasAttribute('data-filter')){activeCategory=b.dataset.filter;activeBrand='';activeStrength='';slice=0;$('#filters').querySelectorAll('button').forEach(el=>el.setAttribute('aria-pressed',String(el===b)));Promise.all([brands(),strengths()]).catch(e=>toast(e.message));loadProducts();}
    if(b.hasAttribute('data-slice')){slice=Number(b.dataset.slice);if(page==='orders')go('orders',{p:slice});else{loadProducts();$('#catalog').scrollIntoView();}}
    if(b.dataset.product)go('product',{id:b.dataset.product});
    if(b.dataset.add){const id=b.dataset.add,n=cart[id]||0;setQuantity(id,n+1);if(cart[id]>n){if(page==='product')go('cart');else toast('Товар добавлен в корзину');}}
    if(b.dataset.dec||b.dataset.inc||b.dataset.remove){const id=b.dataset.dec||b.dataset.inc||b.dataset.remove;setQuantity(id,b.dataset.remove?0:cart[id]+(b.dataset.inc?1:-1));basket();}
    if(b.hasAttribute('data-browse')){location.assign('/#catalog');}
  });
  function nextPage() {
    const next=params.get('next');
    return ['orders','checkout','staff','account'].includes(next)?next:'account';
  }
  $('#search').value=params.get('q')||'';
  $('#sort').value=['price_asc','price_desc','name'].includes(params.get('sort'))?params.get('sort'):'new';
  $('#search').oninput=()=>{clearTimeout(searchTimer);searchTimer=setTimeout(()=>{slice=0;loadProducts();},250);};
  $('#strength-select').onchange=event=>{activeStrength=event.target.value;slice=0;loadProducts();};
  $('#brand-select').onchange=event=>{activeBrand=event.target.value;slice=0;loadProducts();};
  $('#sort').onchange=()=>{slice=0;loadProducts();};
  $('#profile').onclick=()=>go(user?'account':'login');
  count();
  async function start() {
    $('#storefront').hidden=Boolean(page);
    $('#subpage').hidden=!page;
    if(page) $('#subpage').dataset.page=page;
    if(page) show('Загрузка…','');
    try {
      updateUser(await api('me'));
      if(!page) return await Promise.all([categories(),brands(),strengths(),loadProducts(),showcase().catch(()=>{})]);
      if(['cart','checkout'].includes(page)) await loadBasket();
      switch(page) {
        case 'product': return await details(params.get('id'));
        case 'order': return await orderView();
        case 'cart': return basket();
        case 'checkout': return Object.keys(cart).length?checkout():location.replace('/?page=cart');
        case 'orders': await historyView(); if(user && params.get('created')) toast('Заказ №'+params.get('created')+' оформлен');return;
        case 'account': return account();
        case 'login': case 'register': return user?location.replace('/?page='+nextPage()):auth();
        case 'staff':
          if(!user) return go('login',{next:'staff'});
          show('Управление магазином','');
          return window.openStaff(user);
        default: show('Страница не найдена','<a href="/">На главную</a>');
      }
    } catch(e) {
      if(page) show('Не удалось загрузить страницу','<p>'+esc(e.message)+'</p><a href="">Повторить</a>');
      else {toast(e.message);await loadProducts();}
    }
  }
  window.addEventListener('pageshow', event => {if(event.persisted) location.reload();});
  start();
})();
