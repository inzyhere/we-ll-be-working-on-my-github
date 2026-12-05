# Mobster product vision and social interaction model

## Product purpose

Mobster is a relationship- and collaboration-first social platform. It helps people build identities, friendships, communities and creative relationships, then turn those relationships into collaborations that can produce work none of the participants could create alone.

Mobster is not merely a media discovery app with social features attached. Discovery and media are ways for people to find each other, share interests, build trust and collaborate.

The platform should serve both established public figures and people with no existing audience: filmmakers, actors, writers, musicians, artists, developers, educators, independent creators, specialist communities and everyday users.

## Core product pillars

1. Identity: expressive profiles with clear user control, reputation earned through real participation, and safety/privacy settings.
2. Relationships: friendships, follows, private connections, mutual interests and meaningful interaction—not follower counts as the only measure of value.
3. Communities: spaces where people gather around interests, projects, disciplines, locations or shared goals, with clear moderation and membership controls.
4. Collaboration: help people find potential collaborators, communicate skills and interests, propose projects, form teams and credit contributions.
5. Media and conversation: discovery, feeds, live streams, text and audio posts support relationships and creative work rather than define the entire product.

## Collaboration as a first-class workflow

Design for collaboration between people regardless of fame or follower count. A hypothetical filmmaker-to-filmmaker collaboration (for example, James Cameron and Christopher Nolan) illustrates the ambition, not an endorsement or implied affiliation.

Potential future workflow, to be prioritized after core identity, social graph, communities and messaging are dependable:
- User-controlled collaboration interests, skills, roles, availability and project intent.
- Opt-in discovery of people and teams by skill, creative interest, community and project needs.
- Collaboration invitations with consent, clear context and anti-spam controls.
- Project spaces with roles, milestones, files/links, discussion and contribution attribution.
- Clear permissions, ownership, credit, rights and dispute processes.
- Public figures and private individuals receive the same baseline consent and safety protections; fame must not bypass invitation controls.

Do not expose private contact details or imply that a public figure is available for collaboration. No automated outreach or mass invitation feature without explicit user action and robust abuse controls.

## Live-stream interaction: Pulse only

Pulse is the sole built-in live-stream audience-expression experience approved for Mobster. It applies to eligible streams that Mobster has reliably classified as currently live, including supported external providers; it is not limited to broadcasts hosted by Mobster. Its purpose is to make viewers feel that they are living inside the same unfolding moment together, like a concert crowd—not merely watching a stream or pressing a reaction button.

Pulse is visible across the livestream viewing experience, not confined to a small reaction panel. Viewers express genuine feelings about what is happening. Their expressions contribute to a shared, evolving audience moment that other viewers can notice, join, and add their own expressive twist to. Joining must not require copying the initiating expression; different feelings can coexist. The collective signal should emerge from real, voluntary viewer activity, evolve in real time, and fade naturally without obscuring the stream.

Pulse is not a conventional like/dislike counter, generic emoji rail, applause counter, chat replacement, popularity contest, or creator analytics dashboard. Do not add separate Mobster live-stream like/dislike buttons, emoji-reaction rails, applause counters, or additional reaction systems alongside Pulse. Do not repurpose chat or moderation reports as sentiment data. Do not fabricate audience activity, inflate participation, or reward constant reacting.

The implementation must define and test the expressive vocabulary, on-stream visual language, real-time aggregation, privacy thresholds, anti-brigading and anti-harassment safeguards, rate limits, accessibility/reduced-motion behavior, low-bandwidth behavior, and creator pause/disable controls. Pulse must not affect recommendations, ranking, monetization, or moderation decisions. No other live-stream feature expansion is included in this decision.

This boundary applies to Mobster's own live-stream experience. It does not by itself remove distinct, explicitly supported actions against content on external platforms through their official APIs.

## Sequencing and boundaries

Current roadmap remains: backend foundation; authentication/accounts; profiles; discovery/feed/Shorts/playback/download/live; individual user personalization; social features and cross-platform clients; community-wide aggregate intelligence last.

Build the identity, relationship and community foundations so collaboration can be added without a rewrite. Collaboration workflows are future capabilities, not a reason to delay core reliability.

Advertising and creator-platform monetization remain separately deferred in MOBSTER_PLATFORM_EXTENSIBILITY.md. Do not implement ads, billing, subscriptions, payouts or creator monetization as part of this work.
