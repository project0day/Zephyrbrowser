package com.zephyr.browser

/**
 * v1.9.22: cookie consent banners are answered automatically.
 *
 * Injected at document start into every frame (consent platforms often live
 * in an iframe). The mode comes from the bridge on each page, so a change in
 * Settings applies from the next page on: 0 off, 1 reject (a notice that has
 * only an «OK» is still closed), 2 accept.
 *
 * Two passes:
 *  1. known consent platforms by their stable button ids/classes;
 *  2. otherwise a short-labelled button whose fixed / sticky / dialog
 *     container talks about cookies.
 * It runs at load and while the page keeps adding nodes, for 15 s at most,
 * and stops after the first click.
 */
const val COOKIE_HOOK = """(function(){if(window.__zCk)return;window.__zCk=1;
var mode=0;try{var Z=window.Zephyr;mode=Z&&Z.cookieMode?Z.cookieMode():0;}catch(e){}
if(!mode)return;var REJ=mode===1;
var CMP=[
['#onetrust-reject-all-handler','#onetrust-accept-btn-handler'],
['#CybotCookiebotDialogBodyButtonDecline','#CybotCookiebotDialogBodyLevelButtonLevelOptinAllowAll'],
['#didomi-notice-disagree-button','#didomi-notice-agree-button'],
['.qc-cmp2-summary-buttons button[mode="secondary"]','.qc-cmp2-summary-buttons button[mode="primary"]'],
['[data-testid="uc-deny-all-button"]','[data-testid="uc-accept-all-button"]'],
['.cky-btn-reject','.cky-btn-accept'],
['.cmplz-deny','.cmplz-accept'],
['.osano-cm-denyAll','.osano-cm-accept-all'],
['.cm-btn-decline','.cm-btn-accept-all'],
['#cn-refuse-cookie','#cn-accept-cookie'],
['.fc-cta-do-not-consent','.fc-cta-consent'],
['#truste-consent-required','#truste-consent-button'],
['[data-cookiefirst-action="reject"]','[data-cookiefirst-action="accept"]'],
['.iubenda-cs-reject-btn','.iubenda-cs-accept-btn'],
['#axeptio_btn_dismiss','#axeptio_btn_acceptAll'],
['.sp_choice_type_13','.sp_choice_type_11']
];
var REJ_RE=/^(reject|reject all|decline|decline all|deny|deny all|refuse|refuse all|only necessary|only essential|necessary only|essential only|use necessary cookies only|отклонить|отклонить все|отказаться|только необходимые|ablehnen|alle ablehnen|nur notwendige|refuser|tout refuser|rechazar|rechazar todo|rifiuta|rifiuta tutto)$/i;
var ACC_RE=/^(accept|accept all|accept cookies|accept all cookies|allow all|allow cookies|allow|agree|i agree|ok|okay|got it|understood|i understand|принять|принять все|принимаю|согласен|согласна|соглашаюсь|понятно|хорошо|ок|accepter|tout accepter|akzeptieren|alle akzeptieren|aceptar|aceptar todo|accetta|accetta tutto)$/i;
var CK_RE=/cookie|куки|consent|gdpr|datenschutz/i;
var BTN='button,a,[role=button],input[type=button],input[type=submit]';
function vis(el){if(!el)return false;var r=el.getBoundingClientRect();if(r.width<2||r.height<2)return false;
var s=getComputedStyle(el);return s.visibility!=='hidden'&&s.display!=='none'&&s.opacity!=='0';}
function hit(el){try{el.click();return true;}catch(e){return false;}}
function cmp(){for(var i=0;i<CMP.length;i++){var r=document.querySelector(CMP[i][0]),a=document.querySelector(CMP[i][1]);
var b=REJ?r:a;if(vis(b))return hit(b);}return false;}
function label(el){return (el.innerText||el.value||el.getAttribute('aria-label')||'').trim().replace(/\s+/g,' ').replace(/[.!]$/,'');}
function box(b){var e=b.parentElement;for(var d=0;e&&d<10;d++,e=e.parentElement){
if(e===document.body||e===document.documentElement)return null;var s=getComputedStyle(e);
if(s.position==='fixed'||s.position==='sticky'||e.getAttribute('role')==='dialog'||e.getAttribute('aria-modal')==='true'){
var tx=e.textContent||'';return(tx.length<4000&&CK_RE.test(tx))?e:null;}}return null;}
function generic(){var bs=document.querySelectorAll(BTN),acc=null,rej=null,c=null;
for(var i=0;i<bs.length;i++){var b=bs[i],l=label(b);if(!l||l.length>40)continue;
var isR=REJ_RE.test(l),isA=!isR&&ACC_RE.test(l);if(!isR&&!isA)continue;
var k=box(b);if(!k||(c&&k!==c)||!vis(b))continue;c=k;if(isR&&!rej)rej=b;if(isA&&!acc)acc=b;}
if(!c)return false;
var t=REJ?(rej||(c.querySelectorAll(BTN).length<=2?acc:null)):acc;
return t?hit(t):false;}
var done=false,runs=0,tm=null,mo=null;
function run(){if(done||runs>=12)return;runs++;try{if(cmp()||generic()){done=true;if(mo)mo.disconnect();}}catch(e){}}
function later(){if(done||tm)return;tm=setTimeout(function(){tm=null;run();},400);}
function start(){run();if(done)return;try{mo=new MutationObserver(later);
mo.observe(document.documentElement,{childList:true,subtree:true});
setTimeout(function(){if(mo)mo.disconnect();},15000);}catch(e){}}
if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',start);else start();
})();"""
