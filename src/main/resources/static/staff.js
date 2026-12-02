(() => {
  "use strict";
  const labels = {DONE:"Выдан (архив)", CONFIRMED:"В обработке", PAID:"Выдан и оплачен", DEBT:"Выдан в долг", CANCELLED:"Отменён"};
  const transitions = {
    CONFIRMED:[["PAID","Выдать с оплатой"],["DEBT","Выдать в долг"],["CANCELLED","Отменить"]],
    DEBT:[["PAID","Отметить оплату долга"]]
  };
  const pickupDate = new Intl.DateTimeFormat("ru-BY",{dateStyle:"medium",timeStyle:"short",timeZone:"Europe/Minsk"});
  const money = n => new Intl.NumberFormat("ru-BY", {style:"currency",currency:"BYN",maximumFractionDigits:2}).format(n);
  const el = (tag, text, cls) => {
    const node = document.createElement(tag);
    if (text != null) node.textContent = text;
    if (cls) node.className = cls;
    return node;
  };
  function button(text, run, cls = "") {
    const node = el("button",text,cls);
    node.type = "button";
    node.addEventListener("click",run);
    return node;
  }
  async function api(path, method = "GET", body) {
    const options = {method, credentials:"same-origin"};
    if (body) {
      options.headers = {"Content-Type":"application/json","X-VSG-Request":"1"};
      options.body = JSON.stringify(body);
    }
    const res = await fetch("/api/" + path, options);
    const result = await res.json().catch(() => null);
    if (!res.ok) throw new Error(result?.message || "Не удалось выполнить действие. Обновите данные и попробуйте ещё раз.");
    return result;
  }
  async function preparePhoto(file) {
    if (!file) return undefined;
    if (file.size > 15*1024*1024) throw new Error("Выберите фото размером до 15 МБ.");
    const bitmap = await createImageBitmap(file).catch(() => {throw new Error("Файл не открывается. Выберите JPEG, PNG или WebP.");});
    try {
      const ratio = Math.min(1,1200/Math.max(bitmap.width,bitmap.height));
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(1,Math.round(bitmap.width*ratio));
      canvas.height = Math.max(1,Math.round(bitmap.height*ratio));
      const ctx = canvas.getContext("2d");
      ctx.fillStyle = "#fff";
      ctx.fillRect(0,0,canvas.width,canvas.height);
      ctx.drawImage(bitmap,0,0,canvas.width,canvas.height);
      return canvas.toDataURL("image/jpeg",0.82).split(",")[1];
    } finally {bitmap.close();}
  }
  function field(form, title, value, options = {}) {
    const label = el("label",title);
    const node = el(options.choices ? "select" : options.multiline ? "textarea" : "input");
    if (options.choices) options.choices.forEach(([v,t]) => {
      const opt = el("option", t);
      opt.value = v;
      node.append(opt);
    });
    else if (!options.multiline) node.type = options.type || "text";
    Object.assign(node, {value:value ?? "",required:options.required ?? true});
    for (const key of ["min","max","step","pattern","maxLength","placeholder"]) if (options[key] != null) node[key] = options[key];
    label.append(node);
    form.append(label);
    return node;
  }
  const styles = `
    :host {color-scheme:dark;font:inherit;color:var(--ink);background:var(--bg)}
    *,*::before,*::after{box-sizing:border-box}
    header,nav,main{padding:18px clamp(16px,4vw,34px)}
    header{display:flex;align-items:center;justify-content:space-between;gap:16px;border-bottom:1px solid var(--line)}
    h1,h2,h3,p{margin:0}h1{font-size:clamp(22px,4vw,32px)}h2{font-size:22px}h3{font-size:17px}
    nav,.row,.actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.row{justify-content:space-between}
    nav{padding-bottom:0}button,input,select,textarea{font:inherit}
    button{cursor:pointer;color:inherit;background:var(--panel);border:1px solid var(--line);border-radius:8px;padding:8px 12px}
    button:hover{border-color:var(--accent)}button:disabled{opacity:.55;cursor:wait}
    button.primary,button[aria-pressed=true]{background:var(--accent);color:#172313;border-color:transparent;font-weight:650}
    button.danger{color:#ffa38f}button:focus-visible,input:focus-visible,select:focus-visible,textarea:focus-visible,summary:focus-visible{outline:3px solid var(--accent);outline-offset:2px}
    .list{display:grid;gap:10px;margin-top:16px}.card,details{padding:15px;background:var(--panel);border:1px solid var(--line);border-radius:10px;overflow-wrap:anywhere}
    .card[data-status="CONFIRMED"],.card[data-status="NEW"]{background:#37301c;border-color:#776234}
    .card[data-status="PAID"],.card[data-status="DONE"]{background:#1d3828;border-color:#3e7451}
    .card[data-status="DEBT"]{background:#1d3046;border-color:#3f618c}
    .card[data-status="CANCELLED"]{background:#412629;border-color:#85494e}
    .metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(145px,1fr));gap:8px;margin:12px 0 18px}
    .metrics div{display:grid;gap:4px;padding:10px;border:1px solid #303a32;border-radius:8px}
    .cleanup-list{display:grid;gap:8px;max-height:55vh;overflow:auto;margin:12px 0}
    .cleanup-list label{display:flex;align-items:center;gap:8px}
    .cleanup-list input{width:auto}
    .card>*+*,details[open]>form{margin-top:10px}summary{cursor:pointer;font-weight:600}summary span{font-weight:400;color:#babfb9}
    form{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,220px),1fr));gap:12px;align-items:end}
    form p,form .actions{grid-column:1/-1}label{display:grid;gap:5px;font-size:14px;color:#d3d6d0}
    input,select,textarea{border:1px solid var(--line);border-radius:6px;background:var(--bg);color:inherit;padding:9px;width:100%}
    textarea{min-height:45px}small,.muted{color:var(--muted)}ul{padding-left:22px}
    [hidden]{display:none!important}details>button{margin-top:12px}
    .notice{margin:12px clamp(16px,4vw,34px) 0;color:#ffc6b9}.notice:empty{display:none}
    :host{display:block;min-width:0}header,nav,main{padding-inline:clamp(6px,2vw,24px)}
    form,main,.row,label{min-width:0}.paging{display:flex;align-items:center;justify-content:center;flex-wrap:wrap;gap:12px;margin-top:22px}
    .tools{display:flex;align-items:end;justify-content:space-between;flex-wrap:wrap;gap:12px;margin-top:12px}
    .tools label{flex:1 1 190px}.tools button{min-height:42px}
    .badge{padding:4px 10px;background:#393f3c;border-radius:20px;font-size:.85rem}
    .blocked{color:#ffae98}.brand{font-weight:650}
    @media(max-width:560px){nav{gap:5px}nav button{padding:8px;font-size:14px}form{grid-template-columns:minmax(0,1fr)}.actions button{flex:1 1 140px}.row{align-items:flex-start}}
  `;

  window.openStaff = async (knownUser) => {
    if (document.getElementById("staff-workspace")) return;
    const host = el("div");
    host.id = "staff-workspace";
    
    document.querySelector("#page-body").append(host);
    const shadow = host.attachShadow({mode:"open"});
    const css = el("style", styles);
    const panel = el("section");
    const header = el("header"), nav = el("nav"), main = el("main"), alert = el("p", "", "notice");
    alert.setAttribute("role","status");
    const title = el("h1","Рабочий кабинет");
    title.id = "staff-heading";
    panel.setAttribute("aria-labelledby", title.id);
    header.append(title);
    panel.append(header,nav,alert,main);
    shadow.append(css,panel);
    let current = "orders", request = 0, orderFilter = "ALL", userQuery = "", productQuery = "";
    const pageSize = 12;
    const pageIndex = {orders:0,products:0,users:0};
    let account;
    function searchTools(labelText, value, placeholder, apply) {
      const form = el("form",null,"tools");
      const search = field(form,labelText,value,{type:"search",required:false,placeholder});
      const go = el("button","Найти");
      go.type = "submit";
      form.append(go);
      form.onsubmit = event => {event.preventDefault();apply(search.value.trim());pageIndex[current]=0;load()};
      main.append(form);
    }
    function paging(total) {
      if (total <= pageSize) return;
      const bar = el("div",null,"paging");
      const number = pageIndex[current], count = Math.ceil(total/pageSize);
      const prev = button("Назад",() => {pageIndex[current]--;load()});
      const next = button("Дальше",() => {pageIndex[current]++;load()});
      prev.disabled = number === 0;next.disabled = number+1 >= count;
      bar.append(prev,el("span",`Страница ${number+1} из ${count}`),next);main.append(bar);
    }
    const pages = {orders:"Заказы",products:"Каталог",users:"Пользователи"};
    function notify(msg) {alert.textContent = msg}
    function submit(form, text, work) {
      const action = el("button",text,"primary");
      action.type = "submit";
      const group = el("div",null,"actions");
      group.append(action); form.append(group);
      form.addEventListener("submit",async e => {
        e.preventDefault();
        action.disabled = true;
        try {await work(); await load(); notify("Изменения сохранены.")}
        catch (err) {notify(err.message)}
        finally {action.disabled = false}
      });
    }
    async function showCleanup() {
      const seq = ++request;
      notify("");
      main.replaceChildren(el("p","Загрузка…","muted"));
      try {
        const candidates = await api("staff/orders/cleanup");
        if (seq !== request || !host.isConnected) return;
        const list = el("div",null,"cleanup-list");
        const actions = el("div",null,"actions");
        const selections = new Map();
        const remove = button("Удалить выбранные",async () => {
          const ids = [...selections].filter(([,input])=>input.checked).map(([id])=>id);
          if (!ids.length || !window.confirm("Удалить из истории выбранные заказы ("+ids.length+")?")) return;
          remove.disabled = true;
          try {
            const result = await api("staff/orders/cleanup","POST",ids);
            if (seq !== request || !host.isConnected) return;
            await load();
            notify("Удалено из истории: "+result.removed);
          } catch (err) {
            if (seq === request) {notify(err.message);remove.disabled=false;}
          }
        },"danger");
        for (const o of candidates) {
          const label=el("label");
          const input=el("input");
          input.type="checkbox";
          input.checked=true;
          input.onchange=()=>{remove.disabled=![...selections.values()].some(entry=>entry.checked);};
          selections.set(o.id,input);
          label.append(input,el("span","№"+o.id+" · "+o.name+" · "+(labels[o.status]||o.status)+" · "+money(o.total)+" · "+new Date(o.createdAt).toLocaleDateString("ru-RU")));
          list.append(label);
        }
        actions.append(button("Назад",load));
        if (candidates.length) actions.append(remove);
        main.replaceChildren(el("h2","Очистка истории"),el("p",candidates.length
          ?"Заказы старше 30 дней отмечены. Снимите отметки с заказов, которые нужно оставить или ещё обработать."
          :"Заказов старше 30 дней нет.","muted"),list,actions);
      } catch(err) {
        if(seq!==request) return;
        notify(err.message);
        main.replaceChildren(button("Назад",load));
      }
    }
    function orders(rows,statistics) {
      main.append(el("h2","Статистика за текущий месяц"));
      const metrics=el("div",null,"metrics");
      for (const [label,value] of [
        ["Выручка",money(statistics.revenue)],["Сумма подтверждённых заказов",money(statistics.confirmedTotal)],
        ["Средний чек",money(statistics.averageCheck)],["Клиенты",statistics.customers],
        ["Продано единиц",statistics.units],["Подтверждённые заказы",statistics.confirmedOrders]
      ]) {
        const metric=el("div");
        metric.append(el("span",label,"muted"),el("strong",String(value)));
        metrics.append(metric);
      }
      main.append(metrics);
      const row = el("div",null,"row");
      row.append(el("h2","Заказы"));
      const filter = field(row,"Статус",orderFilter,{choices:[["ALL","Все статусы"],...Object.entries(labels)]});
      row.append(button("Очистить",showCleanup));
      main.append(row);
      const list = el("div",null,"list");
      main.append(list);
      const render = () => {
        orderFilter = filter.value;
        list.replaceChildren();
        rows.forEach(o => {
          const card = el("article",null,"card");
          card.dataset.status=o.status;
          const top = el("div",null,"row");
          top.append(el("h3","Заказ №" + o.id),el("strong",labels[o.status] || o.status,"badge"));
          const date = new Date(o.createdAt).toLocaleString("ru-RU");
          card.append(top,el("small",date),el("p",o.name));
          if (o.pickupAt) card.append(el("p","Самовывоз · "+pickupDate.format(new Date(o.pickupAt))+" (Минск)"));
          if (o.comment) card.append(el("p",o.comment,"muted"));
          const items = el("ul");
          o.items.forEach(i=>items.append(el("li",i.name+" × "+i.quantity+" · "+money(i.price*i.quantity))));
          card.append(items,el("strong","Итого "+money(o.total)));
          const actions = el("div",null,"actions");
          (transitions[o.status] || []).forEach(([status,label]) => {
            const btn = button(label,async () => {
              if (["DEBT","PAID","CANCELLED"].includes(status) && !btn.dataset.confirmed) {
                btn.dataset.confirmed="1";
                btn.textContent=({DEBT:"Подтвердить выдачу в долг",PAID:"Подтвердить получение оплаты",CANCELLED:"Подтвердить отмену"})[status];
                return;
              }
              actions.querySelectorAll("button").forEach(b=>b.disabled=true);
              try {await api("staff/orders/"+o.id,"PATCH",{status}); await load(); notify("Статус заказа обновлён.")}
              catch(err) {notify(err.message); actions.querySelectorAll("button").forEach(b=>b.disabled=false)}
            },status==="CANCELLED"?"danger":"primary");
            actions.append(btn);
          });
          if (actions.childElementCount) card.append(actions);
          list.append(card);
        });
        if (!list.childElementCount) list.append(el("p","Заказов с таким статусом пока нет.","muted"));
      };
      filter.onchange = () => {orderFilter = filter.value;pageIndex.orders=0;load()};
      render();
    }
    function products(rows) {
      main.append(el("h2","Каталог"));
      searchTools("Найти товар",productQuery,"Название или бренд",value=>productQuery=value);
      const suggestions = el("datalist");
      suggestions.id = "vsg-product-categories";
      const categories = new Set(["Жидкости","Картриджи","Испарители","Под-системы",...rows.map(p => p.category)]);
      for (const value of categories) {
        const option = el("option");
        option.value = value;
        suggestions.append(option);
      }
      main.append(suggestions);
      const list = el("div",null,"list");
      main.append(list);
      [null,...rows].forEach(p => {
        const details = el("details");
        details.append(el("summary",p ? p.name+" · "+p.stock+" шт. · "+money(p.price) : "Добавить товар"));
        const form = el("form");
        details.append(form);list.append(details);
        const name = field(form,"Название",p?.name,{maxLength:120});
        const category = field(form,"Категория",p?.category,{maxLength:80});
        category.setAttribute("list",suggestions.id);
        const brand = field(form,"Бренд",p?.brand,{required:false,maxLength:120});
        const flavor = field(form,"Вкус, цвет или вариант",p?.flavor,{required:false,maxLength:160});
        const strength = field(form,"Крепость",p?.strength ?? 0,{type:"number",min:"0",step:"0.01"});
        const availability = field(form,"Исходное количество (Availability)",p?.availability ?? p?.stock ?? 0,{type:"number",min:"0",step:"1"});
        const imageUrl = field(form,"Ссылка на фото (HTTPS)",p?.imageUrl,{type:"url",required:false});
        const updateStrength = () => {
          strength.disabled = category.value.trim().toLowerCase() === "под-системы";
          if (strength.disabled) strength.value = "0";
        };
        category.addEventListener("input",updateStrength);
        updateStrength();
        const description = field(form,"Описание",p?.description,{multiline:true,required:false});
        const price = field(form,"Цена, BYN",p?.price,{type:"number",min:"0.01",step:"0.01"});
        const stock = field(form,"Остаток, шт.",p?.stock ?? 0,{type:"number",min:"0",step:"1"});
        const color = field(form,"Цвет карточки",p?.color ?? "#ef7557",{type:"color"});
        const photo = field(form,"Фото товара · JPEG, PNG или WebP, до 15 МБ","",{type:"file",required:false});
        photo.accept = "image/jpeg,image/png,image/webp";
        const preview = el("img");
        preview.alt = "Фотография товара";
        preview.style.cssText = "width:150px;height:120px;object-fit:contain;background:#fff";
        preview.hidden = !p?.hasPhoto;
        if (p?.hasPhoto) preview.src = "/api/products/"+p.id+"/photo";
        form.append(preview);
        const remove = p?.hasPhoto ? field(form,"Удалить текущее фото","",{type:"checkbox",required:false}) : null;
        let pending;
        photo.onchange = () => {
          const current = photo.files[0];
          if (remove) remove.checked = false;
          pending = preparePhoto(current);
          pending.then(data => {
            if (photo.files[0] !== current) return;
            preview.hidden = !data && !p?.hasPhoto;
            if (data) preview.src = "data:image/jpeg;base64,"+data;
            else if (p?.hasPhoto) preview.src = "/api/products/"+p.id+"/photo";
          }).catch(err => notify(err.message));
        };
        if (remove) remove.onchange = () => {
          photo.value = "";
          pending = undefined;
          preview.src = "/api/products/"+p.id+"/photo";
          preview.hidden = remove.checked;
        };
        submit(form,p ? "Сохранить" : "Добавить товар",async () => api("admin/products"+(p ? "/"+p.id:""),p?"PUT":"POST",{
          name:name.value.trim(),category:category.value.trim(),description:description.value.trim(),price:Number(price.value),stock:Number(stock.value),color:color.value,brand:brand.value.trim(),flavor:flavor.value.trim(),strength:Number(strength.value),availability:Number(availability.value),imageUrl:imageUrl.value.trim(),photo:remove?.checked ? "" : await pending
        }));
      });
    }
    function users(rows) {
      main.append(el("h2","Пользователи"));
      searchTools("Найти пользователя",userQuery,"Имя или почта",value => userQuery=value);
      const list = el("div",null,"list");
      main.append(list);
      for (const u of rows) {
        const details = el("details");
        const roles = [["CUSTOMER","Покупатель"],["ADMIN","Администратор"]];
        const summary = el("summary",u.name+(u.telegram_username?" · @"+u.telegram_username:u.email?" · "+u.email:"")+" · "+Object.fromEntries(roles)[u.role]);
        if (u.blocked) summary.append(el("span"," · Заблокирован","blocked"));
        details.append(summary); list.append(details);
        const ownAccount = String(u.id) === String(account.id);
        const form = el("form");details.append(form);
        const role = ownAccount ? null : field(form,"Роль",u.role,{choices:roles});
        const destination = field(form,"Telegram chat_id для уведомлений",u.destination,{required:false,pattern:"-?[0-9]+",placeholder:"Числовой chat_id"});
        const hint = el("p","Для уведомлений откройте бота магазина и нажмите «Старт». Поле можно оставить пустым.","muted");
        form.append(hint);
        function update() {
          const admin = (role?.value ?? u.role) === "ADMIN";
          destination.parentElement.hidden = hint.hidden = !admin;
          destination.disabled = !admin;
        }
        if (role) role.onchange = update;
        update();
        submit(form,"Сохранить",async () => {
          const newRole = role?.value ?? u.role;
          await api("admin/users/"+u.id,"PATCH",{role:newRole,destination:newRole==="ADMIN"?destination.value.trim():null});
        });
        if (ownAccount) continue;
        const access = button(u.blocked ? "Разблокировать" : "Заблокировать",async () => {
          if (!u.blocked && !access.dataset.confirmed) {
            access.dataset.confirmed="1";
            access.textContent="Подтвердить блокировку";
            return;
          }
          access.disabled = true;
          try {await api("admin/users/"+u.id,"PATCH",{blocked:!u.blocked});await load();notify(u.blocked?"Доступ восстановлен.":"Пользователь заблокирован.")}
          catch(err){notify(err.message);access.disabled=false}
        },u.blocked?"":"danger");
        details.append(access);
      }
      if (!rows.length) list.append(el("p","Пользователей по этому запросу нет.","muted"));
    }
    async function load() {
      const seq = ++request;
      const tab = current;
      notify("");
      main.replaceChildren(el("p","Загрузка…","muted"));
      for (const b of nav.children) b.setAttribute("aria-pressed",String(b.dataset.tab === current));
      try {
        const path = {orders:"staff/orders",products:"admin/products",users:"admin/users"}[tab];
        const params = new URLSearchParams({page:String(pageIndex[tab]),size:String(pageSize)});
        if (tab === "orders" && orderFilter !== "ALL") params.set("status",orderFilter);
        if (tab === "products" && productQuery) params.set("q",productQuery);
        if (tab === "users" && userQuery) params.set("q",userQuery);
        const [data,statistics] = await Promise.all([
          api(path+"?"+params),
          tab==="orders"?api("staff/orders/statistics"):null
        ]);
        if (seq !== request || !host.isConnected) return;
        main.replaceChildren();
        const lastPage = Math.max(0,Math.ceil(data.total/pageSize)-1);
        if (pageIndex[tab] > lastPage) {pageIndex[tab]=lastPage;return load()}
        ({orders,products,users})[tab](data.items,statistics);
        paging(data.total);
      } catch(err) {
        if (seq !== request) return;
        notify(err.message); main.replaceChildren(button("Обновить",load));
      }
    }
    try {
      const user = knownUser || await api("me");
      account=user;
      if (user?.role !== "ADMIN") throw new Error("Для рабочего кабинета нужна учётная запись администратора.");
      title.textContent = "Кабинет администратора";
      Object.keys(pages).forEach(k => {
        const btn = button(pages[k],() => {current=k;load()});
        btn.dataset.tab=k;nav.append(btn);
      });
      nav.append(button("Обновить",load));
      await load();
    } catch(err) {notify(err.message)}
  };
})();
