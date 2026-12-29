// 方案二「顶栏直购」交互：移动端导航、筛选与排序下拉自动提交。
(() => {
    const bar = document.querySelector('.store-bar--store');
    if (bar) {
        const toggle = bar.querySelector('.sf-menu-toggle');
        if (toggle) {
            toggle.addEventListener('click', () => {
                const open = bar.classList.toggle('menu-open');
                toggle.setAttribute('aria-expanded', String(open));
            });
            bar.addEventListener('keydown', event => {
                if (event.key === 'Escape' && bar.classList.contains('menu-open')) {
                    bar.classList.remove('menu-open');
                    toggle.setAttribute('aria-expanded', 'false');
                    toggle.focus();
                }
            });
            document.addEventListener('click', event => {
                if (!bar.contains(event.target) && bar.classList.contains('menu-open')) {
                    bar.classList.remove('menu-open');
                    toggle.setAttribute('aria-expanded', 'false');
                }
            });
        }
    }

    const cartPicks = Array.from(document.querySelectorAll('.sf-cart-pick'));
    if (cartPicks.length) {
        const totalEl = document.querySelector('[data-cart-selected-total]');
        const countEl = document.querySelector('[data-cart-selected-count]');
        const updateCartSummary = () => {
            const checked = cartPicks.filter(box => box.checked);
            const list = checked.length ? checked : cartPicks;
            const sum = list.reduce((acc, box) => acc + Number(box.dataset.subtotal || 0), 0);
            const quantity = list.reduce((acc, box) => acc + Number(box.dataset.quantity || 1), 0);
            if (totalEl) totalEl.textContent = '¥ ' + sum.toFixed(2);
            if (countEl) countEl.textContent = String(quantity);
        };
        cartPicks.forEach(box => box.addEventListener('change', updateCartSummary));
        updateCartSummary();
    }

    document.querySelectorAll('select[data-auto-submit]').forEach(select => {
        select.addEventListener('change', () => {
            if (select.form) {
                if (typeof select.form.requestSubmit === 'function') {
                    select.form.requestSubmit();
                } else {
                    select.form.submit();
                }
            }
        });
    });
})();
