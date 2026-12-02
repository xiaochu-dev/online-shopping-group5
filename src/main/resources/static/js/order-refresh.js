const refreshMillis = Number(document.currentScript.dataset.refreshMs);
if (refreshMillis > 0) {
    window.setTimeout(() => window.location.reload(), refreshMillis + 250);
}
