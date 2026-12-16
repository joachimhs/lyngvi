<script>
	import { i18n } from '#lib/i18n.svelte.js';
	import { links } from '#lib/links.js';
	import SectionHead from './SectionHead.svelte';
	import Reveal from './Reveal.svelte';
</script>

<section id="changelog" class="section">
	<div class="page">
		<SectionHead
			kicker={i18n.t.changelog.kicker}
			title={i18n.t.changelog.title}
			lead={i18n.t.changelog.lead}
		/>

		<div class="releases">
			{#each i18n.t.changelog.releases as rel, idx (rel.version)}
				<Reveal delay={Math.min(idx, 3) * 60}>
					<article class="release">
						<header class="meta">
							<div class="ver-row">
								<span class="version mono">{rel.version}</span>
								{#if rel.tag}
									<span class="tag mono">{rel.tag}</span>
								{/if}
							</div>
							<p class="date mono">{rel.date}</p>
							{#if rel.summary}
								<p class="summary">{rel.summary}</p>
							{/if}
						</header>

						<ul class="changes">
							{#each rel.items as item (item.title)}
								<li>
									<span class="cat mono {item.kind ?? 'added'}">{item.label}</span>
									<div class="detail">
										<h3>{item.title}</h3>
										<p>{item.body}</p>
									</div>
								</li>
							{/each}
						</ul>
					</article>
				</Reveal>
			{/each}
		</div>

		<Reveal delay={80}>
			<div class="more">
				<p>{i18n.t.changelog.moreNote}</p>
				<a class="btn" href={links.changelog} rel="noreferrer noopener">
					{i18n.t.changelog.moreLink}
					<svg
						viewBox="0 0 12 12"
						width="10"
						height="10"
						fill="none"
						stroke="currentColor"
						stroke-width="1.5"
						stroke-linecap="round"
						stroke-linejoin="round"
						aria-hidden="true"><path d="M2.5 9.5 9.5 2.5M4 2.5h5.5V8" /></svg
					>
				</a>
			</div>
		</Reveal>
	</div>
</section>

<style>
	.releases {
		border-top: 1px solid var(--line);
	}

	.release {
		display: grid;
		grid-template-columns: minmax(0, 0.72fr) minmax(0, 1.55fr);
		gap: 1.5rem 2.5rem;
		padding: 2rem 0;
		border-bottom: 1px solid var(--line);
	}

	.meta {
		align-self: start;
	}

	.ver-row {
		display: flex;
		flex-wrap: wrap;
		align-items: center;
		gap: 0.55rem;
	}

	.version {
		font-size: 1.05rem;
		font-weight: 600;
		color: var(--text);
		letter-spacing: -0.01em;
	}

	.tag {
		padding: 0.14rem 0.48rem;
		border: 1px solid rgba(34, 211, 238, 0.35);
		border-radius: var(--r-sm);
		background: var(--cyan-soft);
		color: var(--cyan);
		font-size: 0.65rem;
		letter-spacing: 0.08em;
		text-transform: uppercase;
	}

	.date {
		margin-top: 0.35rem;
		font-size: 0.72rem;
		letter-spacing: 0.06em;
		color: var(--faint);
	}

	.summary {
		margin-top: 0.85rem;
		color: var(--dim);
		font-size: 0.88rem;
		line-height: 1.55;
		max-width: 32ch;
	}

	.changes {
		margin: 0;
		padding: 0;
		list-style: none;
		display: grid;
		gap: 1.05rem;
	}

	.changes li {
		display: grid;
		grid-template-columns: 5.5rem minmax(0, 1fr);
		gap: 0.4rem 1rem;
		align-items: baseline;
	}

	.cat {
		font-size: 0.65rem;
		font-weight: 500;
		letter-spacing: 0.09em;
		text-transform: uppercase;
		padding: 0.14rem 0.4rem;
		border-radius: var(--r-sm);
		border: 1px solid var(--line);
		text-align: center;
		color: var(--cyan);
		background: var(--cyan-soft);
	}

	.cat.security {
		color: var(--ok);
		border-color: rgba(61, 220, 151, 0.32);
		background: var(--ok-soft);
	}

	.cat.changed {
		color: var(--warn);
		border-color: rgba(245, 192, 78, 0.32);
		background: var(--warn-soft);
	}

	.detail h3 {
		font-size: 0.96rem;
		color: var(--text);
	}

	.detail p {
		margin-top: 0.25rem;
		color: var(--dim);
		font-size: 0.88rem;
		line-height: 1.55;
	}

	.more {
		display: flex;
		flex-wrap: wrap;
		align-items: center;
		justify-content: space-between;
		gap: 1rem 2rem;
		margin-top: 1.75rem;
	}

	.more p {
		color: var(--faint);
		font-size: 0.86rem;
	}

	@media (max-width: 820px) {
		.release {
			grid-template-columns: minmax(0, 1fr);
			gap: 1.25rem;
		}

		.summary {
			max-width: none;
		}
	}

	@media (max-width: 540px) {
		.changes li {
			grid-template-columns: minmax(0, 1fr);
			gap: 0.35rem;
		}

		.cat {
			justify-self: start;
		}
	}
</style>
