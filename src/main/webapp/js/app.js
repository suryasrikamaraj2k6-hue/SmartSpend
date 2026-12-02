const $=id=>document.getElementById(id);
const api=(path,method='GET',data=null)=>fetch(`api/${path}`,{method,headers:{'Content-Type':'application/x-www-form-urlencoded'},body:data?new URLSearchParams(data):null}).then(async r=>{let x=await r.json();if(!r.ok)throw Error(x.error||'Request failed');return x});
const rupees=n=>'₹'+Number(n||0).toLocaleString('en-IN',{minimumFractionDigits:2,maximumFractionDigits:2});
const monthNow=new Date().toISOString().slice(0,7);
$('today').textContent=new Date().toLocaleDateString('en-IN',{day:'numeric',month:'short',year:'numeric'});
$('date').value=new Date().toISOString().slice(0,10);$('budgetMonth').value=monthNow;$('reportMonth').value=monthNow;
function toast(msg){$('toast').textContent=msg;$('toast').classList.add('show');setTimeout(()=>$('toast').classList.remove('show'),2600)}
function enc(o){return Object.fromEntries(Object.entries(o).map(([k,v])=>[k,v??'']))}
async function refresh(){
 const [sum,tx,bud,goals]=await Promise.all([api(`summary?month=${monthNow}`),api('transactions'),api(`budgets?month=${$('budgetMonth').value||monthNow}`),api('goals')]);
 $('income').textContent=rupees(sum.income);$('expense').textContent=rupees(sum.expense);$('balance').textContent=rupees(sum.balance);
 const row=t=>`<tr><td><b>${t.type}</b></td><td class="${t.type==='INCOME'?'amount-in':'amount-out'}">${t.type==='INCOME'?'+':'−'}${rupees(t.amount)}</td><td>${t.category}</td><td>${t.paymentMode}</td><td>${t.date}</td><td><button class="action" onclick="editTx(${t.id})">Edit</button><button class="danger" onclick="deleteTx(${t.id})">Delete</button></td></tr>`;
 $('transactionRows').innerHTML=tx.length?tx.map(row).join():'<tr><td colspan="6">No transactions yet.</td></tr>';
 $('recentRows').innerHTML=tx.length?tx.slice(0,5).map(t=>`<tr><td><b>${t.type}</b><br><small>${t.description||''}</small></td><td>${t.category}</td><td>${t.date}</td><td class="${t.type==='INCOME'?'amount-in':'amount-out'}">${t.type==='INCOME'?'+':'−'}${rupees(t.amount)}</td><td></td></tr>`).join():'<tr><td colspan="5">No transactions yet. Add your first entry below.</td></tr>';
 $('budgetList').innerHTML=bud.length?bud.map(b=>{let pct=Math.min(100,b.spent/b.limit*100),over=b.spent>b.limit;return `<div class="progress-item"><div class="progress-top"><b>${b.category} ${over?'— Over budget':''}</b><span>${rupees(b.spent)} / ${rupees(b.limit)}</span></div><div class="track"><div class="fill ${over?'over':''}" style="width:${pct}%"></div></div></div>`}).join():'<p class="muted">No budgets for this month yet.</p>';
 $('goalList').innerHTML=goals.length?goals.map(g=>{let pct=Math.min(100,g.saved/g.target*100);return `<div class="goal-card"><h3>${g.name}</h3><strong>${rupees(g.saved)}</strong><p>of ${rupees(g.target)} · ${pct.toFixed(0)}% saved</p><div class="track"><div class="fill" style="width:${pct}%"></div></div><p>${g.date?'Target: '+g.date:'No target date'}</p><label>Update saved amount<input type="number" min="0" step=".01" id="goal-${g.id}" value="${g.saved}"></label><button class="action" onclick="updateGoal(${g.id})">Update</button><button class="danger" onclick="deleteItem('goals',${g.id})">Delete</button></div>`}).join():'<p class="muted">No savings goals yet.</p>';
 await report();
}
async function report(){
 const m=$('reportMonth').value||monthNow,[s,tx]=await Promise.all([api(`summary?month=${m}`),api('transactions')]);
 $('reportSummary').innerHTML=`<div><small>Income</small><b>${rupees(s.income)}</b></div><div><small>Expenses</small><b>${rupees(s.expense)}</b></div><div><small>Net balance</small><b>${rupees(s.balance)}</b></div>`;
 let cats={};tx.filter(t=>t.type==='EXPENSE'&&t.date.startsWith(m)).forEach(t=>cats[t.category]=(cats[t.category]||0)+Number(t.amount));
 let entries=Object.entries(cats).sort((a,b)=>b[1]-a[1]),max=Math.max(1,...entries.map(x=>x[1]));
 $('categoryReport').innerHTML=entries.length?entries.map(([k,v])=>`<div class="progress-item"><div class="progress-top"><b>${k}</b><span>${rupees(v)}</span></div><div class="track"><div class="fill" style="width:${v/max*100}%"></div></div></div>`).join():'<p class="muted">No expenses recorded for this month.</p>';
}
$('transactionForm').addEventListener('submit',async e=>{e.preventDefault();let id=$('transactionId').value;let d=enc({type:$('type').value,amount:$('amount').value,category:$('category').value,paymentMode:$('paymentMode').value,date:$('date').value,description:$('description').value});try{await api('transactions',id?'PUT':'POST',{...d,...(id?{id}:{})});e.target.reset();$('transactionId').value='';$('date').value=new Date().toISOString().slice(0,10);toast('Transaction saved');await refresh()}catch(x){toast(x.message)}});
window.editTx=async id=>{let t=(await api('transactions')).find(x=>x.id===id);if(!t)return;$('transactionId').value=id;['type','amount','category','paymentMode','date','description'].forEach(k=>$(k).value=t[k]);location.hash='transactions'};
window.deleteTx=id=>deleteItem('transactions',id);
window.deleteItem=async(path,id)=>{if(!confirm('Delete this record?'))return;try{await api(`${path}?id=${id}`,'DELETE');toast('Deleted');await refresh()}catch(e){toast(e.message)}};
$('cancelEdit').onclick=()=>{$('transactionForm').reset();$('transactionId').value='';$('date').value=new Date().toISOString().slice(0,10)};
$('budgetForm').addEventListener('submit',async e=>{e.preventDefault();try{await api('budgets','POST',{category:$('budgetCategory').value,limit:$('budgetLimit').value,month:$('budgetMonth').value});e.target.reset();$('budgetMonth').value=monthNow;toast('Budget saved');await refresh()}catch(x){toast(x.message)}});
$('goalForm').addEventListener('submit',async e=>{e.preventDefault();try{await api('goals','POST',{name:$('goalName').value,target:$('goalTarget').value,saved:$('goalSaved').value,date:$('goalDate').value});e.target.reset();$('goalSaved').value=0;toast('Savings goal created');await refresh()}catch(x){toast(x.message)}});
window.updateGoal=async id=>{try{await api('goals','PUT',{id,saved:$(`goal-${id}`).value});toast('Goal progress updated');await refresh()}catch(e){toast(e.message)}};
$('budgetMonth').addEventListener('change',refresh);$('reportMonth').addEventListener('change',report);
refresh().catch(e=>toast('Cannot connect to database: '+e.message));
