// 无脚本时导航保持展开，身份切换、注册和验证码均可通过普通表单操作。
(() => {
    const bar = document.querySelector('.store-bar');
    const menu = bar?.querySelector('.store-menu');
    if (!menu) return;

    function showLinks(open) {
        bar.classList.toggle('menu-open', open);
        menu.setAttribute('aria-expanded', String(open));
    }
    menu.hidden = false;
    bar.classList.add('menu-ready');
    menu.addEventListener('click', () => showLinks(!bar.classList.contains('menu-open')));
    bar.addEventListener('keydown', event => {
        if (event.key === 'Escape' && bar.classList.contains('menu-open')) {
            showLinks(false);
            menu.focus();
        }
    });
})();
