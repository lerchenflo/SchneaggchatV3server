// Highlight the download card matching the visitor's platform and
// move it to the front, so mobile visitors don't have to think
// about which of the three buttons is theirs.
(function () {
    const ua = navigator.userAgent || '';
    let platform = null;
    if (/android/i.test(ua)) platform = 'android';
    else if (/iphone|ipad|ipod/i.test(ua)) platform = 'ios';
    else if (/win|mac|linux/i.test(ua) && !/mobile/i.test(ua)) platform = 'desktop';

    if (!platform) return;

    const card = document.querySelector(`.download-card[data-platform="${platform}"]`);
    card?.classList.add('is-primary');
})();

// Hero screenshot stack: one phone in front, the next one behind it.
// Click (or Enter/Space) cycles through all screens, the dots jump to one.
(function () {
    const stack = document.getElementById('hero-stack');
    if (!stack) return;

    const frames = [...stack.querySelectorAll('.phone-frame')];
    const captions = [...document.querySelectorAll('.hero-shot-caption span')];
    const dotsBox = document.querySelector('.hero-shot-dots');
    let current = 0;

    const dots = frames.map((frame, i) => {
        const dot = document.createElement('button');
        dot.type = 'button';
        dot.setAttribute('aria-label', `Screenshot ${i + 1}`);
        dot.addEventListener('click', () => show(i));
        dotsBox?.appendChild(dot);
        return dot;
    });

    function show(index) {
        current = (index + frames.length) % frames.length;
        const next = (current + 1) % frames.length;
        frames.forEach((frame, i) => {
            frame.classList.toggle('slot-front', i === current);
            frame.classList.toggle('slot-back', i === next);
            frame.classList.toggle('slot-hidden', i !== current && i !== next);
        });
        captions.forEach((caption, i) => caption.classList.toggle('is-active', i === current));
        dots.forEach((dot, i) => dot.setAttribute('aria-current', i === current ? 'true' : 'false'));
    }

    stack.addEventListener('click', () => show(current + 1));
    stack.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            show(current + 1);
        }
    });

    show(0);
})();
