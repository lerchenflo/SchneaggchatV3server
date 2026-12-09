// Animate numbers on load
function animateNumber(num) {
    const target = parseInt(num.textContent, 10) || 0;
    let current = 0;
    const increment = target / 50 || target;
    const timer = setInterval(() => {
        current += increment;
        if (current >= target) {
            num.textContent = String(target);
            clearInterval(timer);
        } else {
            num.textContent = String(Math.floor(current));
        }
    }, 20);
}

document.addEventListener('DOMContentLoaded', function() {
    document.querySelectorAll('.stat-detail-number, .total-number')
        .forEach(animateNumber);
});

// Contributor leaderboard (lines per user, client + server repo added up). Our server asks GitHub
// and keeps a copy for an hour, so this page loads nothing from GitHub itself; when the copy is
// older, the request waits until the server has new numbers.
const CONTRIBUTOR_METRICS = [
    { field: 'added', className: 'added', key: 'stat_contributor_added', text: 'Zeilen hinzugefügt' },
    { field: 'removed', className: 'removed', key: 'stat_contributor_removed', text: 'Zeilen entfernt' },
    { field: 'commits', className: '', key: 'stat_contributor_commits', text: 'Commits' },
];

function applyContributorTranslations() {
    const map = window.__schneaggchatI18n || {};
    document.querySelectorAll('#contributor-toggle [data-i18n], #contributor-grid [data-i18n], .contributor-loading[data-i18n]')
        .forEach((el) => {
            const key = el.getAttribute('data-i18n');
            if (map[key] !== undefined) el.innerHTML = map[key];
        });
}

// Built from elements, not HTML text: login and addresses come from GitHub
function contributorCard(contributor, range) {
    const card = document.createElement('div');
    card.className = 'contributor-card';

    const name = document.createElement('a');
    name.className = 'contributor-name';
    name.href = contributor.profileUrl;
    name.target = '_blank';
    name.rel = 'noopener';
    if (contributor.avatar) {
        const avatar = document.createElement('img');
        avatar.className = 'contributor-avatar';
        avatar.src = contributor.avatar;
        avatar.alt = contributor.login;
        name.appendChild(avatar);
    }
    name.appendChild(document.createTextNode(contributor.login));
    card.appendChild(name);

    const metrics = document.createElement('div');
    metrics.className = 'contributor-metrics';
    CONTRIBUTOR_METRICS.forEach(({ field, className, key, text }) => {
        const metric = document.createElement('div');
        metric.className = 'contributor-metric';

        const value = document.createElement('span');
        value.className = ('contributor-metric-value ' + className).trim();
        value.textContent = String(contributor[range][field]);
        metric.appendChild(value);

        const label = document.createElement('span');
        label.className = 'contributor-metric-label';
        label.setAttribute('data-i18n', key);
        label.textContent = text;
        metric.appendChild(label);

        metrics.appendChild(metric);
    });
    card.appendChild(metrics);

    return card;
}

function renderContributors(contributors, range) {
    const grid = document.getElementById('contributor-grid');
    grid.innerHTML = '';

    contributors
        .slice()
        .sort((a, b) => b[range].added - a[range].added)
        .forEach(c => grid.appendChild(contributorCard(c, range)));

    grid.querySelectorAll('.contributor-metric-value').forEach(animateNumber);
    applyContributorTranslations();
}

function hideContributors() {
    document.getElementById('contributor-loading').style.display = 'none';
    document.getElementById('contributor-toggle').style.display = 'none';
    document.getElementById('contributor-grid').style.display = 'none';
}

fetch('/public/contributors')
    .then(res => (res.ok ? res.json() : Promise.reject(new Error('status ' + res.status))))
    .then(({ contributors }) => {
        // Empty while GitHub never answered since the server started
        if (!contributors || contributors.length === 0) {
            hideContributors();
            return;
        }
        document.getElementById('contributor-loading').style.display = 'none';

        let currentRange = 'recent';
        renderContributors(contributors, currentRange);

        document.querySelectorAll('#contributor-toggle .contributor-toggle-btn').forEach(btn => {
            btn.addEventListener('click', () => {
                currentRange = btn.dataset.range;
                document.querySelectorAll('#contributor-toggle .contributor-toggle-btn')
                    .forEach(b => b.classList.toggle('active', b === btn));
                renderContributors(contributors, currentRange);
            });
        });

        document.addEventListener('schneaggchat:languagechanged', () => renderContributors(contributors, currentRange));
    })
    .catch(hideContributors);
