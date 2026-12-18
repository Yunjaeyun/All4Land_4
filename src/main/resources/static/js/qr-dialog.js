/* 모바일로 열기 QR 확대 카드 동작. data-qr-open 버튼을 누르면 aria-controls로 가리킨 dialog를 연다.
   바깥(배경) 클릭, Esc, 닫기 버튼으로 닫히고, 닫히면 연 버튼으로 포커스를 돌려준다. */
(function () {
    var openers = document.querySelectorAll("[data-qr-open]");
    Array.prototype.forEach.call(openers, function (openBtn) {
        var dialog = document.getElementById(openBtn.getAttribute("aria-controls"));
        if (!dialog || typeof dialog.showModal !== "function") return;
        openBtn.addEventListener("click", function () {
            dialog.qrOpener = openBtn;
            dialog.showModal();
        });
        if (dialog.dataset.qrBound) return;
        dialog.dataset.qrBound = "true";
        var closeBtn = dialog.querySelector("[data-qr-close]");
        if (closeBtn) closeBtn.addEventListener("click", function () { dialog.close(); });
        dialog.addEventListener("click", function (event) {
            if (event.target !== dialog) return;
            var r = dialog.getBoundingClientRect();
            var inside = event.clientX >= r.left && event.clientX <= r.right && event.clientY >= r.top && event.clientY <= r.bottom;
            if (!inside) dialog.close();
        });
        dialog.addEventListener("close", function () {
            if (dialog.qrOpener) dialog.qrOpener.focus();
        });
    });
})();
