(() => {
  "use strict";
  const labels = {NEW:"Новый", READY:"Готов к выдаче", DONE:"Выдан", CANCELLED:"Отменён"};
  const transitions = {NEW:[["READY","Готов к выдаче"],["CANCELLED","Отменить"]], READY:[["DONE","Выдать заказ"],["CANCELLED","Отменить"]]};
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
    :host {color-scheme:dark;font:16px/1.45 system-ui,sans-serif;color:#f4f3ed}
    *,*::before,*::after{box-sizing:border-box}
    header,nav,main{padding:18px clamp(16px,4vw,34px)}
    header{display:flex;align-items:center;justify-content:space-between;gap:16px;border-bottom:1px solid #353938}
    h1,h2,h3,p{margin:0}h1{font-size:clamp(22px,4vw,32px)}h2{font-size:22px}h3{font-size:17px}
    nav,.row,.actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.row{justify-content:space-between}
    nav{padding-bottom:0}button,input,select,textarea{font:inherit}
    button{cursor:pointer;color:inherit;background:#272b2b;border:1px solid #555b58;border-radius:8px;padding:8px 12px}
    button:hover{border-color:#ff7659}button:disabled{opacity:.55;cursor:wait}
    button.primary,button[aria-pressed=true]{background:#ff7758;color:#171716;border-color:transparent;font-weight:650}
    button.danger{color:#ffa38f}button:focus-visible,input:focus-visible,select:focus-visible,textarea:focus-visible,summary:focus-visible{outline:3px solid #ff997f;outline-offset:2px}
    .list{display:grid;gap:10px;margin-top:16px}.card,details{padding:15px;background:#202424;border:1px solid #393d3b;border-radius:10px;overflow-wrap:anywhere}
    .card>*+*,details[open]>form{margin-top:10px}summary{cursor:pointer;font-weight:600}summary span{font-weight:400;color:#babfb9}
    form{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,220px),1fr));gap:12px;align-items:end}
    form p,form .actions{grid-column:1/-1}label{display:grid;gap:5px;font-size:14px;color:#d3d6d0}
    input,select,textarea{border:1px solid #555d58;border-radius:6px;background:#151918;color:inherit;padding:9px;width:100%}
    select{background:#151918}textarea{min-height:45px}small,.muted{color:#c0c5be}ul{padding-left:22px}
    .notice{margin:12px clamp(16px,4vw,34px) 0;color:#ffc6b9}.notice:empty{display:none}
    @media(max-width:560px){nav{gap:5px}nav button{padding:7px;font-size:14px}}
  `;
  let active = false;
  window.openStaff = async (knownUser) => {
    if (active) return;
    active = true;
    const host = el("div");
    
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
    let current = "orders", request = 0, orderFilter = "ALL", userQuery = "";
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
    function orders(rows) {
      const row = el("div",null,"row");
      row.append(el("h2","Заказы"));
      const filter = field(row,"Статус",orderFilter,{choices:[["ALL","Все статусы"],...Object.entries(labels)]});
      main.append(row);
      const list = el("div",null,"list");
      main.append(list);
      const render = () => {
        orderFilter = filter.value;
        list.replaceChildren();
        rows.filter(o => orderFilter === "ALL" || o.status === orderFilter).forEach(o => {
          const card = el("article",null,"card");
          const top = el("div",null,"row");
          top.append(el("h3","Заказ №" + o.id),el("strong",labels[o.status] || o.status));
          const date = new Date(o.createdAt).toLocaleString("ru-RU");
          card.append(top,el("small",date),el("p",o.name + " · " + o.phone));
          if (o.comment) card.append(el("p",o.comment,"muted"));
          const items = el("ul");
          o.items.forEach(i=>items.append(el("li",i.name+" × "+i.quantity+" · "+money(i.price*i.quantity))));
          card.append(items,el("strong","Итого "+money(o.total)));
          const actions = el("div",null,"actions");
          (transitions[o.status] || []).forEach(([status,label]) => {
            const btn = button(label,async () => {
              if (status === "CANCELLED" && !btn.dataset.confirmed) {
                btn.dataset.confirmed="1";
                btn.textContent="Подтвердить отмену заказа №"+o.id;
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
      filter.onchange = render;
      render();
    }
    function products(rows) {
      main.append(el("h2","Каталог"));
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
      const search = field(main,"Найти пользователя",userQuery,{type:"search",required:false,placeholder:"Имя или почта"});
      const list = el("div",null,"list");
      main.append(list);
      function render() {
        list.replaceChildren();
        const needle = search.value.trim().toLocaleLowerCase("ru");
        userQuery = search.value;
        rows.filter(u=>(u.name+" "+u.email).toLocaleLowerCase("ru").includes(needle)).forEach(u => {
          const details = el("details");
          const roleName = {CUSTOMER:"Покупатель",SELLER:"Продавец",ADMIN:"Администратор"}[u.role];
          details.append(el("summary",u.name+" · "+u.email+" · "+roleName));
          list.append(details);
          if (u.role === "ADMIN") {details.append(el("p","У этой учётной записи права администратора."));return}
          const form = el("form");
          details.append(form);
          const role = field(form,"Роль",u.role,{choices:[["CUSTOMER","Покупатель"],["SELLER","Продавец"]]});
          const channel = field(form,"Уведомления",u.channel || "EMAIL",{choices:[["EMAIL","Электронная почта"],["TELEGRAM","Telegram"]]});
          const destination = field(form,"Контакт продавца",u.destination);
          const hint = el("p","","muted");
          form.append(hint);
          function update() {
            const seller = role.value === "SELLER", tg = channel.value === "TELEGRAM";
            channel.disabled = destination.disabled = !seller;
            destination.type = tg ? "text" : "email";
            destination.required = seller;
            destination.pattern = tg ? "-?[0-9]+" : ".*";
            destination.placeholder = tg ? "Числовой chat_id" : "seller@example.com";
            hint.textContent = !seller ? "Выберите роль продавца, чтобы назначить получателя уведомлений." : tg ? "Продавец должен открыть бота и нажать «Старт». Введите числовой chat_id его чата с ботом." : "На этот адрес будут приходить уведомления о новых заказах.";
          }
          role.onchange = update; channel.onchange = () => {destination.value="";update()}; update();
          submit(form,"Сохранить",() => api("admin/users/"+u.id,"PATCH",{
            role:role.value,channel:role.value==="SELLER"?channel.value:null,destination:role.value==="SELLER"?destination.value.trim():null
          }));
        });
        if (!list.childElementCount) list.append(el("p","Пользователей по этому запросу нет.","muted"));
      }
      search.oninput = render; render();
    }
    async function load() {
      const seq = ++request;
      const tab = current;
      notify("");
      main.replaceChildren(el("p","Загрузка…","muted"));
      for (const b of nav.children) b.setAttribute("aria-pressed",String(b.dataset.tab === current));
      try {
        const path = {orders:"staff/orders",products:"products",users:"admin/users"}[tab];
        const data = await api(path);
        if (seq !== request || !host.isConnected) return;
        main.replaceChildren();
        ({orders,products,users})[tab](data);
      } catch(err) {
        if (seq !== request) return;
        notify(err.message); main.replaceChildren(button("Обновить",load));
      }
    }
    try {
      const user = knownUser || await api("me");
      if (!user || !["SELLER","ADMIN"].includes(user.role)) throw new Error("Для рабочего кабинета нужна учётная запись сотрудника.");
      title.textContent = user.role === "ADMIN" ? "Кабинет администратора" : "Кабинет продавца";
      const accessible = user.role === "ADMIN" ? Object.keys(pages) : ["orders"];
      accessible.forEach(k => {
        const btn = button(pages[k],() => {current=k;load()});
        btn.dataset.tab=k;nav.append(btn);
      });
      nav.append(button("Обновить",load));
      await load();
    } catch(err) {notify(err.message)}
  };
})();
