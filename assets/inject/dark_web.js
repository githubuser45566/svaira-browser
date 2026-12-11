(function () {
    'use strict';
    if (document.getElementById('svaira-dark-web')) return;
    var style = document.createElement('style');
    style.id = 'svaira-dark-web';
    style.textContent = [
        ':root { color-scheme: dark !important; }',
        'html { filter: invert(0.92) hue-rotate(180deg) !important; background: #0f1116 !important; }',
        'img, video, picture, canvas, svg, [style*="background-image"] {',
        '  filter: invert(1) hue-rotate(180deg) !important;',
        '}'
    ].join('\n');
    (document.head || document.documentElement).appendChild(style);
})();
