# MeshUp on your computer

[🇩🇪 Deutsch](README.md) · 🇬🇧 English

An Electron app for using MeshUp on your computer – like WhatsApp on a computer, but without a
server. Your chats stay on your phone. The computer listens on the local network, the phone
connects with end-to-end encryption (Noise) and handles everything over the same routes as
in the app.

The same interface is also available **in the browser without installing anything** at
[`https://meshup.3xd.eu/web/`](https://meshup.3xd.eu/web/) – like WhatsApp Web; the phone then connects
through a tunnel via the mesh node (see [MeshUp in the browser](#meshup-in-the-browser)).

What works:
- Read and write chats, reply (clicking the quote jumps to it), react, **edit**
  (also ↑ in the empty field), **delete** for me/everyone, **forward** (as in the app, “Recently contacted” on top,
  “More chats” below, contacts without a chat via search – phone at level 38 or later), message info (with the delivery
  route and the reason why a message is still on its way; clicking the clock on the bubble opens it –
  older apps provide neither, in which case the previous text stays); messages that
  were not sent carry a red exclamation mark as in WhatsApp – clicking it sends
  them **again** via the phone (for an album, all unsent items) or deletes them. To the right of
  the input field as in Element X: a plain microphone while it is empty, the round send button
  as soon as there is text (fades in briefly; right-click: “Schedule message”); the draft is kept per chat
- **Emojis** as in Element and Discord: the smiley button opens a picker with search (name, shortcode and
  keywords, English and German), categories as a bar (a click jumps there, highlighted while scrolling),
  “Recently used” by frequency and recency, a selectable skin tone and, at the bottom, the name and `:shortcode:` of the
  emoji under the mouse; keyboard: Tab, arrow keys, Enter, Esc. In the input field, `:` plus two characters
  at the start of a word suggests matching emojis (`:bee` → 🐝 `:bee:`, 🍺 `:beer:`, 🍻 `:beers:`, 🪲 `:beetle:` …; ↑/↓, Enter
  or Tab, Esc – Enter does not send then), `:bee:` immediately becomes 🐝 (Ctrl+Z brings the shortcode back); not
  in URLs or times such as 12:30. Also when editing, in a text status and in replies to a status.
  React with any emoji via “+” next to the quick reactions (see [Emojis](#emojis))
- **Stickers** as in WhatsApp (phone at level 35 or later): in the chat without a bubble, transparent, animated WebP and Lottie play
  by themselves; a click shows it large with “Add to favourites”, and the menu also has “Add to sticker pack”. A “Stickers” tab in
  the emoji picker (recently used, favorites, packs from the phone, search by emoji or word) – one click sends.
  **Create stickers** on the computer: choose an image, drag it in, paste it or use “Cut out subject” on a photo,
  “Cut out” automatically or with a click on the subject (computed in the window itself, nothing goes to a server),
  crop, erase, white border (see [Stickers](#stickers)). **Shared sticker packs** (phone at level 39 or later) as a card
  with the first stickers and “Add”
- **Custom emoji of the networks** (phone at level 41 or later): Steam emoticons (later Discord/Matrix emoji) appear as a small image
  at line height in the text, large when the message consists only of emoji, and in the reactions – instead of “:name:” (which is
  in the tooltip and is used when copying)
- **Threads** as in Element and Matrix `m.thread` (phone at level 36 or later): “Reply in thread” in the message menu
  (⌄/right-click) and as an icon on hover; below the root a summary (“3 replies”, last reply,
  unread dot). The thread replaces the timeline (header “← Thread · chat name”, the root on top) – with the same
  composer including attachments, drag & drop, voice message, sticker, poll and scheduling. Menu ⋮ → “Threads” (with the
  number of unread replies) shows all threads of the chat on the right, “All” or “Mine”. Reading is tracked per thread;
  replies with `replyFallback` (only the fallback for devices without threads) show no quote (`renderer/threads.js`,
  `renderer/threadview.js`)
- **Send photos, videos and files** – pick them, drag them in or **paste them from the
  clipboard with Ctrl+V** (screenshots, images from the browser, files copied in the file
  manager). Preview as in WhatsApp Web (`renderer/sendview.js`) above the conversation – chat header and chat list remain
  visible: the tools on top (**Crop and rotate** as in the app – frame with handles, rule-of-thirds lines, rotate by
  90°, free, 1:1, 4:3, 3:4 or 16:9; quality; remove item), the item large in the middle, below it the
  caption as a pill with emoji picker, at the bottom all items with “+” and the round send button; several become an
  album. A cropped image goes out as a new image file (PNG stays PNG, otherwise JPEG), the original is kept for editing
  again. Videos with their own player (`renderer/videotrim.js`, in the style of the videos in the chat) and **Trim video**
  (level 19): filmstrip with handles for start and end, the selection loops, time in tenths of a second; for a
  status at most as long as the phone allows (`storyVideoMaxMs`). The cutting is done on the phone while converting
  (`trimStartMs`, `trimEndMs` on `sendMedia` and `storyPost`)
- **Copy image** and **Save as …**; open and save files, full screen for paging through
- **Videos right in the chat** as in Telegram on a computer: thumbnail with duration and size, one click
  plays it in the bubble (the aspect ratio is kept) with its own slim bar – play/pause,
  seeking by clicking or dragging, time, sound on/off and full screen: that hands over to the full-screen view,
  where the video continues at the same position (and in real full screen if desired); on closing
  (✕, clicking next to it, Escape) it pauses and stays at that position in the bubble. Videos that are not loaded yet stream: the loading circle shows the
  progress, playback starts as soon as the first chunks from the phone have arrived, seeking fetches that position first,
  ✕ cancels. If the phone itself does not have the video yet, it downloads it and the computer waits for that.
  After that it is in the cache and plays without the phone, too. Only one video with sound plays at a time
  (voice messages, statuses and calls pause it as well), scrolling away pauses; short videos without sound
  loop silently like GIFs and start by themselves the next time – right the first time if the
  phone already reports that a video has no sound (`file.audio`: it reads that from the file as soon as it is
  completely there, and remembers it until the restart). Albums open the full-screen view
  with the same player, replies show a quoted video with a thumbnail. Keyboard, when the
  video has the focus: Space or K plays or pauses, ←/→ seek 5 s, M toggles the sound, F
  full screen; Escape leaves full screen
- **GIFs** loop silently as in the app – GIF files (the bubble loads the file, up to 8 MiB; larger ones show
  the thumbnail) and GIFs as video (`file.gif`, for instance from WhatsApp), in the bubble and in full screen; GIFs sent
  from the computer go out unchanged as a file
- **Images load sparingly** (`renderer/mediaload.js`): only when they are (about to be) visible, at most four requests
  at once, what is wanted (full screen, playback) first; photos in bubble, album, quote and overview scaled down by the phone
  (`media` with `preview`). On the computer, photos, thumbnails, profile pictures, statuses and voice messages are kept in the
  cache on disk (`media-cache`, `meshup-media:`) and are available without the phone even after a restart;
  at most 64 MiB in the interface's memory, released as soon as nothing shows them anymore
- **In the background** (notification area, minimized, tab behind another) the interface only maintains the state, the notifications
  and the counter; drawing happens when it becomes visible. After one minute it closes the open chat on the phone and
  opens it again on return – never as read (blue check marks only while the window is in front)
- **Music and other audio files** in the chat as in the app: cover, title and artist (the phone
  reads the tags and sends them along as `file.music`, the cover via `media` with `cover`; older
  apps do not – then MIME type and file name count), seeking by clicking, dragging or ←/→, time and
  1×/1.5×/2×; “Open” and “Save as …”. Playback uses the same chunked transfer as
  videos, so it already works while loading; only one audio source at a time (music, voice messages and
  videos pause each other). In the send dialog an audio file can be listened to beforehand;
  chat list and quotes show “🎵 Title – Artist”
- Record **voice messages** (Opus; the phone repacks them into Ogg just like those from the app) with
  a live waveform – as in the app up to 30 minutes, in anonymous groups (no files) 3 minutes
  at a fixed 16 kbit/s, a notice 15 s before, and at the end it is sent (`src/renderer/voicelimits.js`); play back with smooth progress, seeking by clicking or dragging and
  speed 1×/1.5×/2×. Played here, it also counts as heard on the phone. The waveform
  is computed by `src/renderer/voicewave.js` exactly like the app; if it is missing or in the old format
  (older app), it is recomputed here from the audio file and remembered. “Save as …” in the message's
  menu stores it as Ogg/Opus, named as in the app (`MeshUp_Sprachnachricht_YYYYMMDD_HHMMSS.ogg`,
  walkie-talkie messages too; not for “View once”), in the browser as a download
- **Polls** in the style of the app: vote with selection circles, profile pictures and bars,
  vote details with timestamp (live while open: new votes appear right away), create with
  reorderable options – a started one first asks “Discard poll?” on closing. From
  level 6 with a duration (“Ends”, the bubble locks at the end according to the computer's clock) and
  “End poll” for your own (message menu, details); afterwards “Final results”
- Map section for locations (from the phone, if allowed there)
- **Request live location** (phone at level 7 or later): bubbles “You asked for the live location” and
  “Anna wants to see your live location” with the state (waiting, shared, declined, expired – according to the
  computer's clock); request in the attachment menu (one-to-one chats), decline and share with a duration as in the app.
  Android only grants the phone the location while the app is open – otherwise it says “Confirm on your phone”,
  and the phone shows a notification with “Share”
- **Contacts and events** as cards as in the app (read completely by the phone, field `card`):
  business card with photo or initials, company and first number, several stacked; event as a
  calendar sheet with the time in your own zone (and the time there if its zone differs). Details
  with all fields (a click copies), “Save contact (.vcf)” and “Add to calendar (.ics)” (opens
  the default app); received .vcf/.ics files likewise. The phone turns .vcf and .ics files sent
  from the computer into cards
- Chat info on the right (contact, group with members and admin actions), search in the chat and across
  all chats, mute, pin, favorites, disappearing messages, clear, delete,
  block, leave group
- **Chat menu in the chat list** as in WhatsApp on a computer (`src/renderer/chatmenu.js`):
  right-click on the row, arrow ⌄ on hover, context-menu key or Shift+F10 – info,
  mute, pin, mark as read or unread, favorite, block, leave
  group, clear, delete (with confirmation); for chats via a bridge only what goes there
  (plus “Archive” in the other network). Unread and archiving need level 14 on the phone
- **Chat list as in the app** (phone at level 44 or later, `src/renderer/chatlist.js`): filter chips with check marks and counts, plus one
  chip per network; “Archived” on top with its own view (“Archived chats stay archived when new messages
  arrive.”), “Archive” and “Unarchive” in the chat menu with “Undo” – in MeshUp, for network chats too,
  independent of “Archive in …” in the network; “+” as a menu (new chat, group, broadcast)
- **Chat preview** as in the app (`src/renderer/app.js`): hovering briefly over profile picture, name or last
  message shows the latest messages as small bubbles next to the row without opening the chat – “more” only
  reads, nothing counts as read, the open chat on the phone stays; below it “Open chat”. On a touchscreen, a long press on the
  picture; time, counter and ⌄ do not trigger it
- **Custom lists** (phone at level 45 or later, `src/renderer/chatlists.js`): after “Groups” one chip per list (emoji, list color),
  at the end “+” for “Create new list” in the sidebar (name with emoji, ten colors, suggestions, “Add people or
  groups”); right-click or long press on a list: edit or delete, “Add to list” in the
  chat menu (reordering from level 53, all filter chips from level 54, the network chips too from level 55 – see below).
  Stored on the phone and the same on all of
  your own phones ([multi-device](../docs/mehrgeraete.md#eigene-listen-der-chatliste) (German))
- **Starred messages:** set or remove the star in the message menu; all starred ones via
  the menu ⋮, those of one chat in the chat info – a click jumps to the message
- **Pinned messages:** bar at the top of the chat (a click jumps there, × unpins), pin for
  24 hours, 7 or 30 days and unpin in the message menu – whatever the phone allows is allowed
- **View once:** only a placeholder (“Photo” with the one, “Open on your phone” or
  “Opened”); the phone does not hand such media to the computer in the first place. Sending works from
  feature level 48 of the phone in the send view: the one on the right in the caption (a
  single photo or video, without a caption, never in original quality) – in network chats only where `netCaps.viewOnce`
  allows it (`viewOnceKinds`, bridge link 1.24 `viewoncesend.v1`); `viewOnce: true` on “sendMedia”/“scheduleMedia”
- **No write permission:** in network chats in which your own account may not write, the same notice as in the app
  replaces the input – “Only admins can send messages”, “Only admins and moderators …”, for Matrix “Writing
  only from level … – you have …”, otherwise “You may not write in this chat” (from feature level 49 of the phone:
  `readOnly`, `writeNotice`, `sendLevel`, `ownLevel` on “chats”; bridge link 1.25 `readonly.v1`). Older phones: as
  before “Only admins …” in groups with `announce`
- **Communities** (from feature level 46 of the phone, MeshUp communities from 47, `src/renderer/communities.js`): rail entry
  “Communities” after “Calls” with an overview as in the app (per community a header with a square picture, “Announcements”, up to three
  groups, “View all”) and the page of a community (description, all groups, a click on the picture shows it large like a
  profile picture). “New community” at the top and in the menu ⋮ – MeshUp first, below it the networks that support it; admins add
  groups (new with contacts, or existing ones), remove them and edit picture, name and description. In groups in which
  only admins send, the notice replaces the input; the group info has the switches and, on a member, “Make
  admin”/“Dismiss as admin”. Older phones: rail entry locked or without MeshUp communities
- **Members of a community** (from feature level 50 of the phone, `src/renderer/communities.js`): on the page of the
  community “Invite members” (add contacts, copy or reset the invite link – only what the network
  supports) and “N members” with the badges “Admin”/“Moderator” and “View all” with search; a click on a member →
  “Message …” or “View info”. MeshUp, WhatsApp and Matrix communities (bridge link 1.26
  `communitymembers.v1`); “community” with `members`, `addMembers`, `inviteLink`, `memberChat`
- **Invitations to communities** (from feature level 51 of the phone, `src/renderer/communities.js`): at the top of the
  “Communities” section one card per invitation, “Invitation to {community}” with “Decline”/“Accept” (MeshUp and Matrix spaces,
  bridge link 1.27), counter on the icon; “Invite contacts” of a MeshUp community sends invitations, invitees are listed with
  “Invited”/“Declined” among the members (menu: revoke or hide). Event “communityInvites”, “community”
  with `invites`, `inviteAnswer`, `inviteRevoke`
- **WhatsApp invitations, view once and comments** (from feature level 52 of the phone, `src/renderer/netinvite.js`,
  bridge link 1.28): an invitation to a WhatsApp group or community as a card (picture of the group, name, “Invitation to a
  WhatsApp group”, text, “Valid until …”, “Join” – then opens the chat; expired ones and your own are locked), below
  incoming messages with an invite link “Join group” (“joinInvite” {message} or {chat, link}); view-once media
  that WhatsApp only sends to the phone as a row “View once – Can only be opened in WhatsApp on the phone” or “Sent from another
  device”; in the announcement group of a community without admin rights, the input in the thread (comments,
  `threadReplies`), in the main timeline still “Only admins …”. Check: `tools/netinvite-e2e.js`
- **Gaps in lists and communities** (from feature level 53 of the phone, `src/renderer/chatlists.js`, `communities.js`):
  “Move left”/“Move right” on the list chip (“chatListOrder”); delete a MeshUp community (“Delete community” with confirmation,
  “community” `dissolve`; dissolved: notice and “Remove from list”, `dismiss`); on a member “Remove from community”
  (`removeInfo`, `removeMember` – MeshUp, for networks only with `remove` in `communityCmds`, bridge link 1.29); pictures of
  groups not joined (`avatarId` on `groups`). E2E: `tools/lists-e2e.js`, `tools/mesh-community-e2e.js`,
  `tools/community-e2e.js`
- **Reorder all filter chips** as in WhatsApp (from feature level 54 of the phone, `src/renderer/chatlists.js`,
  `chatlist.js`): “chatLists” and the event carry `filters` {order, hidden} – “Unread”, “Favorites”, “Groups”
  (`@unread`, `@favorites`, `@groups`) and the lists in one order after “All”, plus hidden built-in ones. The chips
  appear in this order; right-click on any except “All”: “Move left”/“Move right” (“chatFilterOrder” {order}
  with all keys), on built-in ones “Hide” (“chatFilterHide” {filter, hidden}); their menu and that of “All”
  bring hidden ones back. A hidden selected filter counts as “All” (it stays remembered). Phones at
  level 53 send no `filters`: built-in ones first, only lists can be reordered (“chatListOrder”). E2E: `tools/lists-e2e.js`
- **Reorder and hide network chips** (from feature level 55 of the phone, feature `chatNetFilters`): `filters.order` also names
  the networks with chats (fixed key `@net:<network>`, such as `@net:whatsapp`) at their position, `filters.hidden` also
  hidden networks. The computer puts its network chips (networks with chats in the list) there; a network without a position
  stays at the end as before. Right-click on a network chip: “Move left”/“Move right” (the same “chatFilterOrder” with
  the network keys) and “Hide” (“chatFilterHide” {filter: “@net:…”}) – only the chip goes, the chats stay under
  “All” (notice with “Undo”); “All” and the menus of the others bring it back. A selected hidden
  network chip counts as “All” (it stays remembered); a remembered network chip applies, as before, only while the network has chats.
  No new request. With phone level 54 the networks are fixed behind the lists, without a menu; a computer at level 54
  skips the network keys, and the phone then leaves the networks in their place. E2E: `tools/lists-e2e.js` (levels 54 and 55)
- **Group calls on/off** (from feature level 56 of the phone, feature `groupCalls`): MeshUp groups in “chats” carry
  `callsOff` – then there is no group call button in the chat header (for admins either) and no “Call again” in the call list.
  Admins see the switch “Group calls” in the group info under “Group settings” (in announcement groups too,
  where it is off at first; “chatInfo” `groupSettings.calls`/`canCalls`, “community” `settings {chat, calls}`). Older phones: no
  switch, buttons as before. E2E: `tools/mesh-community-e2e.js`
- **Feed** (from feature level 62 of the phone, `src/renderer/feed.js`, rules in `feedlogic.js`; [Feed](../docs/feeds.md)): rail
  entry “Feed” after “Status” (number of new posts) with the timeline as in the app – “What’s new?” and hashtag chips as filter on
  top, posts as cards: photo grid (1–4, click → full screen with paging), video with play button and length, link card,
  reaction chips, heart and quick picker, comment, “Share in feed”, “Share to chat”, ⋮ with “Reactions”, “Delete” (also
  other people’s comments under your own posts) and “Hide posts from …”. Pages: post with comments (replies with reference,
  photos or a video via the image button or paste), feed of an account (follow, hide, open chat), people (Following ·
  Followers · Contacts, ⋮ → Hidden, remove follower), hashtag; Esc goes one page back. “New post” as a dialog: text, up to
  four photos or one video via picker, drop or paste. In chats a message whose link is a shared post becomes the card “Post in
  feed”, the message menu offers “Post in feed”, and a contact’s info shows “Feed” with “Follow” and the three latest posts.
  The computer stores nothing itself: every page asks the phone (“feed” with `action`), the event “feed” says when to refresh.
  Older phones: rail entry locked, shared posts stay link and link preview. **From level 63**, as in the app since: **edit**
  your own posts and comments (⋮ → “Edit”, the card shows “· edited”; photos, video and reference stay, mentions move
  with the text), post **GIFs** (one file on its own, unchanged) and play them looping in the card, **trim a video before posting**
  (scissors on the preview, the same editor as for a status, at most 3 minutes), **mention followers** (“@” suggests them –
  in the dialog and in the comment field; highlighted in the text, a click opens the account’s feed) and **notifications** for new followers, follow requests, comments, replies, reactions and mentions (event “feedNotice”; which kinds is set on
  the phone under Feed → Settings, whether and with text under Settings → Notifications of this computer; one per post and kind, a click opens the post or the account’s feed; none while
  the feed is open in front; only what happens while connected). Phones at level 62: none of this, a GIF goes as a photo
  (phonecompat.js `feedEdit`, `feedMentions`, `feedGif`, `feedTrim`, `feedNotices`). Protocol: “feed” actions `edit`
  `{post, text, mentions}` and `mentionable`; `send` takes `mentions`, `trimStartMs`/`trimEndMs` and a single GIF file; posts carry
  `canEdit`, `editedAt`, `mentions`, `gif`. **From level 64**, what the app could already do: accept or decline **follow
  requests** (People → Followers, on top; count on the tab and on “People”; the notification “… wants to follow you” leads
  there), the **“Follow me” link** in your own feed (QR code, copy link), **search** above the timeline (searched on the
  phone, Esc clears), the phone’s **feed settings** (gear: who can follow me, keeping posts from others, autoplay videos,
  notifications per kind), **share with a comment** (field in the dialog, shown above the original on the card), the phone’s
  **draft** in “New post” (loads, saves while typing and on close, posting clears it), **“Block …”** on a post (with
  confirmation) and **videos in the card** (fully downloaded on the phone and autoplay on: muted loop, up to 20 MB; click →
  player with sound). Phones at level 63: none of this (phonecompat.js `feedRequests`, `feedFollowLink`, `feedSearch`,
  `feedSettings`, `feedBoostComment`, `feedDraft`, `feedBlock`, `feedInlineVideo`). Protocol: “feed” actions
  `answerRequest` `{key, accept}`, `followLink`, `prefs`/`setPrefs`, `draft`/`saveDraft`, `block` `{key}`; `timeline` takes
  `query`, `boost` takes `comment`; `people` lists `requests`, posts carry `comment` and `video.ready`/`size`, replies carry
  `autoplay`. **From level 65:** **polls** (in the card one row per option with bar, percentage and count; vote, change,
  click again to take the vote back, “Poll ended” locks the rows – also on shared copies; in “New post” the poll icon: 2 to
  6 options, duration 1/3/7 days or no end, the question is the text), **scheduled posts** (clock in “New post” → “Post
  later”: in 1 hour, tonight at 8 pm, tomorrow at 8 am, in 24 hours, or date and time with the dialog of scheduled
  messages; text, photos, video or GIF, poll – the phone copies the uploads and posts at that time, even without the
  computer; in your own feed the list “Scheduled” with time, thumbnail, “Post now” and “Delete”) and **high-quality photos**
  (switch under Feed settings → Media with the same note as in the app; when posting from the computer the phone's
  setting applies; card and full view show the full file once the phone has it – in the card automatically up to 8 MB –,
  otherwise the preview with “Preview” on the tile or “Loading full quality…” in the full view, which makes the phone
  fetch it). Phones at level 64: none of this – a poll shows as text, a photo as its preview (phonecompat.js `feedPolls`,
  `feedSchedule`, `feedHqPhotos`). Protocol: posts carry `poll` `{options, endsAt, counts, total, myVote, ended}`; “feed”
  actions `vote` `{author, post, option}` (`null` takes the vote back), `schedule` `{text, at, uploads, mentions, poll,
  trimStartMs, trimEndMs}`, `scheduled` (also listed by `author` for your own account, with `exactAlarms`),
  `cancelScheduled`/`postScheduled` `{scheduled}`; `send` takes `poll` `{options, days}`; `prefs`/`setPrefs` know
  `hqPhotos`; photos carry `full` `{ready, size}`, fetched via “fileInfo”/“fileChunk”/“download” with `feed` and `photo`
  (index). **From level 66**, what the app gained since: **multiple-choice polls** (square boxes, every option toggles
  on its own, shares relative to everyone who voted, “N people voted”; a “Multiple choice” switch when composing or
  scheduling), **ending your own poll early** (⋮ → “End poll”, with confirmation), **“View votes”** (⋮ or a click on
  the vote count: the names per option – author only) and **editing scheduled posts** (“Edit” in the “Scheduled” list:
  text, mentions, poll, time; the copies of the photos or video on the phone stay, are removed or are replaced by new
  files – removing single photos is app-only). Phones at level 65: none of this (phonecompat.js `feedPollMulti`,
  `feedPollEnd`, `feedPollVoters`, `feedScheduleEdit`). Protocol: `poll` adds `multi`, `myVotes`, `voters`, `closedAt`,
  `own`; `vote` takes `options` (the whole vote; `option` still works); `endPoll` `{post}`, `voters` `{post}`,
  `editScheduled` `{scheduled, text, at, mentions, poll, media: "keep" | "none", uploads}`; the “feed” event also fires
  when a feed file finished loading on the phone (`feedFileReady`). **Large files:** whatever the card doesn't load by
  itself (a high-quality photo over 8 MB, a video over 20 MB, a photo whose full file the phone doesn't have yet)
  carries a button with the size or the “HD” mark – a click loads it into the card with progress. E2E:
  `tools/feed-e2e.js`, in the browser `tools/feed-web-e2e.js`
- **Search in the communities** (overview without a new level; from feature level 57 of the phone, feature `communitySearch`, also
  groups not joined and messages only from community chats): search field and chips “All”, “Unread”, “MeshUp” and one per
  network (with the number of communities with unread items; the chip stays remembered in localStorage), searched with folding
  (`textfold.js`: “sud” finds “Süd” – the name search of the chat list too), matches highlighted in names, matching groups
  instead of the newest in the card, “Messages in communities” (“search” with `communities: true`), “Reset filter”, Esc
  clears the search, Ctrl+F jumps into it; dissolved MeshUp communities at the end. From eight groups on, the page of a community
  has a search field. From level 57, MeshUp communities carry `groupNames` (`[{id, name}]`). E2E: `tools/mesh-community-e2e.js`
- **Scheduled messages:** right-click on send → “Schedule message” (date and time); above the
  input field “Scheduled: n”, on the right the list for editing, deleting and sending right away. The
  phone sends at that time – even if the computer is off by then
- **Group info:** from 15 members on a search field “Search members” (name and number or identifier, without accents,
  as in the app); network groups show the number of all members, large Matrix rooms with “… and 234 more
  members”. From level 22, as in the app, **manage members**: a click on a member → “Message …”,
  “Remove from group”, in Matrix “Ban” (with a reason), “Add members” (contacts of the network or by
  number or identifier), banned people with “Unban”, invitees with “Revoke”
- **Info about a member** (from level 26) like “View info” in the app: a click on a member in the group info
  (as an admin or with management rights, “View info” in the menu), on the name or picture at the sender in the history or on
  a mention opens the info on the right – for MeshUp members the short ID, about, groups in common and blocking,
  for contacts in a network the badge, number and online status; at the top “Message” (for MeshUp members also voice and
  video call). The one-to-one chat is only created on clicking “Message”; “Back” leads to the group info with search and
  position. Not for myself and not for anonymous members. Older phones: a click opens the chat including its info as before
- New chat with contacts – from level 17 also with **contacts from WhatsApp** (section “Via WhatsApp”, the chat
  is created via the bridge as when forwarding) –, **new group**
- **Status:** view, reply to and like (heart next to “Reply”), post your own text and
  photo statuses – via “+” at the top or “My status” (menu “Photos & videos”, “Text”, “From the clipboard”) in
  the same view as when sending (crop, several at once, each one a status); from level 18 also
  **video status** and the **status privacy** as in the app (My contacts, … except, Only share with; ⋮ at the top or
  the pill at the bottom left). See views including likes; muted contacts collapsed at the very bottom
  (right-click on a status: mute or unmute). In the viewer, **avatar and name** of someone else's
  status lead to the chat with the author, as does “Open chat” in the menu ⋮ (muting is there, too) – from level 20 also for
  statuses from WhatsApp (the one-to-one chat there is created via the bridge), older phones only for MeshUp contacts; menu,
  confirmation and the search for the chat pause the status. A click on the status quote of a
  reply opens the status exactly there (otherwise “Status update no longer available”). As long as a status is open, the
  screen does not turn off (powerSaveBlocker on the computer, Screen Wake Lock in the browser). While it is on its way, “My status” shows, like the
  app, a ring with “Uploading … %” or “Sending … %”. While a photo status is still loading, the time stands still
  (loading circle, after 6 s “Your phone is taking a little longer …”); if it fails, “Try again”. The next photo is loaded
  ahead of time. The overview as in the app: one arc per status around the profile picture (unseen ones in a gradient, seen ones
  gray), chips “All”, “MeshUp” and one per network as soon as there are statuses from another network. **Drag & drop:** dragging photos and
  videos onto the status overview (or the empty page next to it, as long as no chat is open) shows “Drop photos or
  videos here for a new status” and, on dropping, opens the same view as “Photos & videos” (several become
  one status each, videos from level 18); other files only with the notice “Only photos and videos can become a status”.
  An open chat next to it keeps accepting files itself
- **Status editor as in the app** (`renderer/storyeditor.js`, dimensions, colors and fonts in `renderer/storylayers.js`, cards in
  `renderer/storycards.js`, choosing weather and music in `renderer/storypickers.js`): a photo, a video or – for a text status – a
  9:16 color canvas, black and large, round tools at the top right
  - **Text:** as many as you like, ten fonts, style and alignment, 27 colors and one of your own, outline, background, neon or shadow
    with color, weight and opacity, size on the slider on the left. Clicking a text rewrites it; on the canvas, clicking next to it
    writes another one
  - **Draw:** pen, marker, neon, eraser, stroke width on the slider; undo (Ctrl+Z)
  - **Emojis, stickers, photos, weather and music** as layers. The phone asks for weather and music (from level 68; the switches under
    Settings → Advanced on the phone apply here, too); the computer only gets the result, never the address or token of the music
    server. Clicking a card switches between wide and 1:1
  - **Layers:** drag (snaps to the center; onto the bin at the bottom removes), enlarge with the handle or the mouse wheel, rotate with
    the upper handle or Shift + mouse wheel (snaps at 0°/90°, Alt suspends that); by keyboard Tab, arrow keys, + − and [ ], Enter, Del.
    Cropping only as long as nothing lies on top. Closing something you have started asks first
  - **What goes out:** the computer finishes photos and canvases with the same routine that draws the preview (`paintAll`) and sends an
    ordinary photo – that works with every phone. Plain text on a color stays a real text status; texts with a link are also in the
    caption. With music the phone turns it into a video. From level 68 it puts the transparent image sent along on top of a video;
    phones at levels 40 to 67 get layers as data in the previous extent (text with outline or box, emojis, stickers, pen), below that
    they are locked for videos
- **Calls:** accept and decline voice and video calls and place calls yourself (buttons in the
  chat header), start group calls as a voice or **video call** (selection as in the app) and
  **join** a running one, **share your screen**, mute, camera on/off, **switch device** –
  hand over to the phone in the middle of a call or bring it here (see Calls)
- Typing indicator for the other side, notifications, counter on the icon; what you read on the computer
  also disappears from the phone's notifications. Notifications about messages,
  calls and emergency alerts show, on Windows and Linux, the **profile picture** of the sender or the
  group, cut out round (without a profile picture, the MeshUp icon)
- **Notifications as in WhatsApp Desktop** (`renderer/notifyrules.js`, `main/chatnotes.js`):
  only for new, unread messages from others in chats that are not muted, not for the open chat while
  the window is in front; at most once per message (remembered via the ID of the last message, `lastId`,
  across a reconnect, too); no **backlog** – after connecting only what arrived at most one
  minute earlier. **One** notification per chat, the next message replaces it (Windows
  and macOS via the same identifier, Linux closes the old one). **Read on the phone** (or here, muted,
  chat gone): it disappears – also from the desktop's list, whose count docks
  such as Ubuntu Dock and Dash to Dock show. **Counter on the icon** = unread messages in chats that are
  not muted, as in the app: macOS in the Dock, Linux via the LauncherEntry interface (matching
  `meshup.desktop`), gone at 0. Disconnected from the phone, the last state stays (like the chat list);
  logged out or quit, counter and notifications disappear
- **Emergency alerts:** if the phone receives an emergency alert (from a contact or from nearby), MeshUp shows
  it immediately – alert window with name, text, origin and location (OpenStreetMap in the browser),
  “Seen” and “I’m coming” reply via the phone; plus a system notification and flashing, even
  when the window is hidden (see Emergency alerts)
- **Icon in the notification area** (Windows, Linux): a click shows or hides the window, red dot for
  unread messages (on Windows additionally on the taskbar). Closing keeps MeshUp running
  there, “Quit MeshUp” in the icon's menu quits. **On the Mac in the menu bar:** monochrome icon
  (template – macOS colors it like the others, light and dark; `src/assets/trayTemplate.png`, @2x), next to it the number
  of unread messages; a click opens the menu (open MeshUp, unread, quit), the Dock shows the number as well
- **Updates itself** as an AppImage, on Windows and on the Mac (see Automatic updates)
- **In the app menu and dock** as an AppImage on Linux, too: it registers itself so that the dock shows the
  right icon and MeshUp can be pinned; can be turned off under Settings → General (see Linux: AppImage in the
  app menu and dock)
- **Start at login** (Linux, Windows, macOS), on by default: MeshUp starts **in the notification area** – only the icon
  appears (on the Mac in the Dock), the window stays closed, notifications still arrive. Both can be turned off under
  Settings → General (see Autostart)
- **A connection that holds:** if the phone sleeps or disappears, the computer notices within
  20 to 45 seconds and says so honestly (“Phone is asleep – reconnecting …”); after waking up,
  the phone reconnects within a few seconds. In push mode the computer wakes a
  sleeping phone itself (see Connection to the phone)
- **Outdated app on the phone:** a clear notice with a link to the nightly, unavailable buttons
  are locked and say why; **different phone:** a subtle notice and “Link again”
- **Layout like WhatsApp Web** (`renderer/nav.js`): on the left a rail with Chats (number of chats with unread messages),
  Status (dot for new ones), Feed (dot for new posts), Calls (number of new missed ones) and Communities (number of open
  invitations), at the bottom Settings
  and your own profile picture – in a
  narrow window it becomes a bar at the bottom as in the app. On startup a **loading screen** (`renderer/boot.js`:
  logo, “Loading your chats …” or “Connecting to …”, progress, “End-to-end encrypted”) until the
  chat list has arrived from the phone – at most 9 s, then the notice on the left explains what MeshUp is waiting for. Colors like the app
  (`ui/theme/Theme.kt`, light and dark), font Roboto like the app (shipped in `renderer/fonts/`, see
  License notices). On the computer a **custom title bar** in the app's design (`renderer/titlebar.js`): logo, name and round
  buttons for minimizing, maximizing and closing (on the Mac the system's traffic lights). **Select fields** (such as the network in
  “New community”, the target in the sticker editor) are drawn by MeshUp itself instead of the system list of `<select>`
  (`renderer/meshselect.js`): field like the input fields, list in the style of the menus with a check mark on the selected entry, also above
  dialogs, readable in light and dark; keyboard as with `<select>` (arrows, Home/End, Enter, Escape closes only the list)
- **Settings** (rail on the left): **Theme** as a separate item at the top (System, Light, Dark – below it what
  currently applies; until 2026-10 under “Chats”), emoticons → emojis, animations; notifications on
  or off and with or without the text of the message (in the browser also the page's permission); the linked phone (link
  again, unlink or log out), keyboard shortcuts, help and info (version, updates, license); on the computer additionally
  General (Start at login, Start in the notification area, Show in app menu). Remembered on
  this computer or in this browser
- **Audio** (Settings → Audio, `src/renderer/audiodevices.js`): choose the recording and playback device – microphone
  and speaker or headphones, with “System default (name)” first. Applies to everything with sound: recording and
  playing voice messages, calls including ringtone and ringback tone, videos, video notes, music and status. Below it “Test microphone” with
  a level meter and “Play test sound”. ID and name are remembered (so the device is found again even after a new ID); if the selected one
  is not connected, it is listed as “not connected” and MeshUp uses the default device until it is back.
  During a call the microphone switches along without the call dropping (also when unplugging and plugging in a
  headset). In the browser the page asks for the microphone once so that it can name the devices; without
  `setSinkId` (Safari) only the microphone remains to choose, without `AudioContext.setSinkId` (Firefox) calls run via the
  default device
- **Edit profile** (level 16): name, about and profile picture (upload, remove, view) – the phone stores and
  distributes them like the app's profile editor; plus the MeshUp ID for copying
- **Call list** (level 16) as in the app: direction as an arrow, missed ones in red, identical consecutive ones as “(2)”, duration;
  a click opens the chat, call again on the right. New missed ones are counted by the rail on the left
- **Media, links and docs** (level 16, `renderer/gallery.js`) in the contact, group and network info: count and the
  newest photos, a click opens the overview in the panel on the right – photos and videos by month (full screen for
  paging, “Show in chat”), documents (open, save) and links (with thumbnail); page by page from the phone – images only
  for visible tiles and at most four at once, otherwise requests ran into the timeout; whatever does not arrive shows an
  icon (click: once more)
- **Smooth like WhatsApp Web** (`renderer/motion.js`): chat switches, new messages, menus, dialogs, notices,
  the panel on the right and the emoji picker fade in and out briefly (only transform/opacity, 120–240 ms); when
  a chat moves up, the chat list glides along, badges appear and disappear softly. A chat that was already opened
  is there instantly on switching back, at the remembered position; on first opening, placeholders instead of an empty
  area. New states from the phone draw only what has changed (a new check mark swaps only the check mark – hover,
  text selection and running playback stay). Follows the system's “reduced motion” and can be turned off in the
  settings (Chats) under “Animations”. In the browser also usable on a phone (narrow window: chat list or conversation)

## Download (Nightly)

Built after every push to `main`, together with the APK in the release
[`nightly`](https://git.3dns.eu/dom1nic/meshup/releases/tag/nightly):

- **Linux:** [meshup-desktop-nightly-x86_64.AppImage](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-x86_64.AppImage)
  or for ARM (arm64/aarch64, for instance Raspberry Pi 4/5 or Snapdragon laptops)
  [meshup-desktop-nightly-arm64.AppImage](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-arm64.AppImage)
  – make it executable (`chmod +x meshup-desktop-nightly-*.AppImage`) and start it; on the
  first start it registers itself in the app menu (see [Linux: AppImage in the app menu and dock](#linux-appimage-in-the-app-menu-and-dock))
- **Windows:** [meshup-desktop-nightly-setup.exe](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-setup.exe)
  – not signed, so SmartScreen asks the first time (“More info” →
  “Run anyway”)

- **Mac:** [Apple Silicon (arm64)](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-mac-arm64.dmg)
  or [Intel (x64)](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-mac-x64.dmg)
  – drag MeshUp into “Applications”. Without a Developer ID certificate the app is only ad hoc signed: run
  `xattr -cr /Applications/MeshUp.app` once in the terminal, after that it starts normally. The first time, macOS asks for microphone, camera,
  local network and the keychain (“MeshUp Safe Storage” – MeshUp uses it to protect its key); ad hoc signed,
  it asks for the keychain again after every update, with a Developer ID it does not. Built on our own Mac runner
  (see [macOS](#macos)), so sometimes ready a little later than Linux and Windows

All of them update themselves afterwards (see below).

## Getting started

```bash
cd desktop
npm install
npm start
```

Pairing: in MeshUp on the phone, **Menu ⋮ → Linked devices → Link a device**, and scan the
QR code. Phone and computer must be able to reach each other on the same network (Wi-Fi, VPN,
Tailscale …). After that, the phone finds the computer again even at a new address (mDNS).

Installation packages (AppImage/deb, NSIS on Windows, dmg and zip on macOS):

```bash
npm run dist
npx electron-builder --win nsis   # Windows installer on Linux: needs Wine including wine32
npx electron-builder --mac --config electron-builder.mac.cjs   # on the Mac: dmg + zip for arm64 and x64, ad hoc signed
```

On the Mac, do not build from a folder of OneDrive, iCloud and the like: their Finder metadata on the files makes codesign
fail (“resource fork, Finder information, or similar detritus not allowed”).

## Linux: AppImage in the app menu and dock

An AppImage does not come with a `.desktop` file. GNOME, KDE and the like, however, map a window to a
`.desktop` file via its Wayland app_id or X11 WM_CLASS – without one the dock only shows a
default icon, and pinning does not work. Hence (`src/main/desktopentry.js`):

- **Window ID:** `desktopName` in `package.json` is `meshup.desktop`. From it Electron sets
  `CHROME_DESKTOP`, the Wayland app_id `meshup` and, on X11, `WM_CLASS` = `"meshup", "meshup"`
  (verified with Electron 44: `WAYLAND_DEBUG` shows `set_app_id("meshup")`, `xprop` the WM_CLASS).
  `StartupWMClass=meshup` covers X11, on Wayland the file name additionally matches the app_id.
- **On startup as an AppImage** MeshUp creates or brings up to date (`$XDG_DATA_HOME`,
  default `~/.local/share`):
  - `applications/meshup.desktop` – Name, Comment (en/de), `Exec="<path of the AppImage>" %U`
    (spaces and special characters escaped according to the Desktop Entry Spec), `TryExec`, `Icon=meshup`,
    `StartupWMClass=meshup`, `Categories=Network;InstantMessaging;Chat;`, `Terminal=false`,
    `StartupNotify=true`. No `MimeType=x-scheme-handler/meshup`: `meshup://link?…` only appears in the
    pairing QR code for the phone; the computer cannot do anything with such links.
  - `icons/hicolor/<n>x<n>/apps/meshup.png` for 48, 64, 128, 256 and 512 (from `src/assets/icon.png`)
    and `icons/hicolor/scalable/apps/meshup.svg`.

  Writing only happens when the path of the AppImage or the icon changes – after an auto-update
  usually not at all; if the AppImage is moved, the next start catches up (until then
  `TryExec` hides the old entry). Afterwards `update-desktop-database` and
  `gtk-update-icon-cache` are called if installed and if their cache already exists there – MeshUp does not
  create a new cache, because GTK measures its age only by the topmost folder and an unmaintained
  cache would later hide the icons of other programs. Errors only end up in the log.
- **Turning it off:** Settings → General → **Show in app menu** (off) or `MESHUP_NO_DESKTOP_INTEGRATION=1`
  – both remove the entry and icons again. The icon in the notification area would be the wrong place for this,
  because GNOME does not show the notification area at all without an extension. Anyone who
  already integrates the AppImage with AppImageLauncher or Gear Lever turns it off here. A
  `meshup.desktop` without `X-MeshUp-AppImage=true` (that is, not from MeshUp) stays untouched.
- **Nothing** is created in the deb package (it installs its own `/usr/share/applications/meshup.desktop`
  with `StartupWMClass=meshup` and `Icon=meshup-desktop` – `linux.syncDesktopName`), during development
  (`npm start`), in test runs (`MESHUP_HIDDEN`, `MESHUP_SCREENSHOT`) and when `APPIMAGE` is merely
  inherited, for instance from the terminal of VSCodium (itself an AppImage). For testing there is
  `MESHUP_DESKTOP_INTEGRATION=1` – it only works together with a separate, absolute `XDG_DATA_HOME`.
- **Window and notification-area icon:** window and notification area carry `src/assets/icon.png` (the
  window on X11 as `_NET_WM_ICON` at 512 px – that is what Alt+Tab and window lists show); on
  Wayland there is no window icon, there it comes from the `.desktop` file.

## Autostart

Settings → General → **Start at login** (`src/main/autostart.js`, switch in
`src/renderer/autostart.js`). **On by default:** on the first start (flag `autostartDefault` in `flags.json`)
MeshUp turns autostart on once – also after an update from a version without autostart. After that only the
setting counts; turned off stays off. Whether it is on, MeshUp reads from the system every time – anyone who removes the
entry there sees that here as well.

- **Linux:** `autostart/meshup.desktop` in `$XDG_CONFIG_HOME` (default `~/.config`), which GNOME, KDE, Xfce and the like
  start at login. `Exec="<path of the AppImage>" --autostart` (in the deb package `/opt/MeshUp/meshup`), `TryExec`,
  `Icon=meshup`, `StartupWMClass=meshup`, `StartupNotify=false`, `X-GNOME-Autostart-enabled=true`,
  `X-MeshUp-Autostart=true`. If the AppImage is moved, the next start updates `Exec`. Turned off in the desktop
  environment (KDE `Hidden=true`, GNOME `X-GNOME-Autostart-enabled=false`) counts as off. A `meshup.desktop` without
  `X-MeshUp-Autostart=true` stays untouched (the switch reports that). Not available during development
  (`npm start`) and from an AppImage without a valid `APPIMAGE` – the path under `/tmp/.mount_…` is only valid until
  quitting.
- **Windows:** entry under `…\CurrentVersion\Run` via `app.setLoginItemSettings` (with `--autostart`); disabled in
  Task Manager counts as off, turning it on enables it again.
- **macOS:** login item via `app.setLoginItemSettings` (from macOS 13 SMAppService – if it first has to be allowed in
  System Settings, MeshUp says so). MeshUp recognizes a start at login by `wasOpenedAtLogin`.
- **Start in the notification area** (on the Mac “Start in the background”; on by default, flag `autostartShowWindow` in
  `flags.json`): after the autostart
  the window stays closed, MeshUp runs with the icon in the notification area (on the Mac in the Dock) and notifies as usual. Without
  an icon in the notification area the switch is locked – otherwise the window would never open. The decision is only made at startup,
  toggling does not rewrite the entry. If the autostart calls a MeshUp that is already running, it stays as it is.
- For testing: `MESHUP_AUTOSTART_TEST=1` with a separate, absolute `XDG_CONFIG_HOME` and `MESHUP_AUTOSTART_EXEC=<path>`
  (Linux, also without a package and in invisible runs).

## Proxy

Settings → **Proxy** (only on the computer, not in the browser): switch “Use proxy”, type **SOCKS5** or **HTTP**
(CONNECT), server, port, optionally user name and password, “Test connection” (logs in to the mesh node through the proxy –
with a throwaway key, so it is certain that the node answers). For Tor: SOCKS5, `127.0.0.1`, port 9050 (Tor Browser 9150).
Stored in `proxy.json` in the data folder (0600), the password encrypted with the system's keychain where possible.

- **What goes through it:** everything MeshUp itself sends to the internet on this computer – the connection to the mesh node
  (“computer on the go”, control and data connections), wake-up calls to the phone, updates (electron-updater), and whatever Chromium
  loads otherwise. The destination goes to the proxy as a name (SOCKS5 address type 3 or `CONNECT host:port`): no DNS on the computer.
- **What stays direct:** the phone on the same Wi-Fi (it connects to us; mDNS), loopback and links that open in the system's
  browser.
- **Fail-closed:** if the proxy is on, there is no fallback to direct – if it is unreachable (or the entry is
  incomplete), nothing goes out. Switching applies immediately: connections to the node and tunnels close and are re-established
  over the new route.
- **Structure:** `src/main/proxy.js` is a verbatim copy of `meshup_node/gateway/src/proxy.js` (SOCKS5 per RFC 1928/1929, HTTP
  CONNECT, fetch through the proxy; `test/proxy.test.js` keeps both identical). `src/main/proxynet.js` holds the setting and the routes:
  Node.js in the main process directly via `proxy.js`; Chromium cannot do SOCKS5 with authentication, so all sessions
  (including those of electron-updater and fetches without a session, `app.setProxy`) point to a forwarder on `127.0.0.1:<random>`
  that tunnels via `proxy.js`. It requires random credentials that only MeshUp knows (event `login`) – other
  programs on the machine cannot use it as an open door to the proxy. Page: `src/renderer/proxy.js`.

## Automatic updates

The AppImage, the Windows installation and the Mac app update themselves (`src/main/updater.js`,
electron-updater). Shortly after startup and then every four hours – after an error already
after half an hour, after waking up immediately – MeshUp reads `latest-linux.yml` (on arm64
`latest-linux-arm64.yml`), `latest.yml` or `latest-mac.yml` from the release `nightly`. If there is a higher version there, it downloads in the background
(the AppImage only fetches the changed blocks) and at the top of the chat list or above the
pairing card it says “Update ready”. **Restart** installs right away, otherwise it happens
on the next quit (“Quit MeshUp” on the icon in the notification area – closing the window
is not enough then). The menu ⋮ has the version and **Check for updates**
(`src/renderer/update.js`).

- The version is `0.1.<number of commits on main>` and increases with every push; major and minor
  come from `package.json`.
- The file names carry no version, the AppImage is replaced in place. On
  Windows the installer installs silently over the existing installation.
- Not updated are `npm start`, unpacked builds and the deb package (which only exists
  via `npm run dist`).
- **Mac:** signed with a Developer ID, Squirrel.Mac installs as usual. Ad hoc signed (without a certificate), Squirrel.Mac
  installs nothing – then electron-updater downloads and verifies the zip (sha512) as usual, and after quitting a
  small script swaps the bundle and opens MeshUp again (`src/main/macupdate.js`, from Unified Remote Manager;
  log in `~/Library/Logs/MeshUp/update.log`). That only works where MeshUp may write: started from the disk image or
  in quarantine (App Translocation), Settings → Help says “move MeshUp to the Applications folder”.
  An Intel build on Apple Silicon switches to the matching one in the process.
- `MESHUP_NO_UPDATE=1` turns the check off, `MESHUP_UPDATE_URL=<address>` queries a
  different server instead of the nightly release.

Trying it out without a release: two builds with different versions and a local server.

```bash
npx electron-builder --linux AppImage --publish never -c.extraMetadata.version=0.1.900 -c.directories.output=dist/alt
npx electron-builder --linux AppImage --publish never -c.extraMetadata.version=0.1.901 -c.directories.output=dist/neu
python3 -m http.server -d dist/neu 8080 &
MESHUP_UPDATE_URL=http://127.0.0.1:8080/ MESHUP_DATA_DIR=/tmp/meshup-test ./dist/alt/MeshUp-0.1.900.AppImage
```

The workflow “Desktop Nightly” ([`.gitea/workflows/desktop.yml`](../.gitea/workflows/desktop.yml)) runs
independently of the app and only manually (`npm ci`, `npm test`, Wine from the
Ubuntu packages for the Windows installer), and attaches AppImage, installer, `latest*.yml` and the blockmap to the
release `nightly`; it needs no further secrets.

## macOS

The workflow “Desktop Nightly macOS” ([`.gitea/workflows/desktop-mac.yml`](../.gitea/workflows/desktop-mac.yml),
modeled on Unified Remote Manager) runs after every push to `main` that touches `desktop/`, and manually,
on our own runner `macos-arm64` – separate from “Desktop Nightly”, so that Linux and Windows do not wait for the Mac. It builds dmg and zip for Apple Silicon and Intel
(`electron-builder.mac.cjs` via `package.json` → `build`) and attaches them with `latest-mac.yml` and the blockmaps to the
release `nightly` (a separate section in the release text, with commit and date).

- **Signing:** with the secrets `MAC_CSC_LINK` (Developer ID certificate as .p12, base64) and `MAC_CSC_KEY_PASSWORD`
  the workflow creates its own keychain and signs with Hardened Runtime (`mac/entitlements.plist`: JIT,
  microphone, camera); with `APPLE_ID`, `APPLE_APP_SPECIFIC_PASSWORD`, `APPLE_TEAM_ID` and the variable
  `MAC_NOTARIZE=true` it is also notarized. Without a certificate ad hoc (“-”) – Apple Silicon does not start code that is
  not signed at all.
- **Privacy prompts:** microphone, camera and local network (Bonjour `_meshup-desktop._tcp`) with their own text in
  English (`build.mac.extendInfo`) and German (`mac/de.lproj/InfoPlist.strings`).
- **Icons:** `src/assets/icon-mac.png` on Apple's grid (area 824 of 1024, shadow) for Dock and Finder, plus
  the template icon of the menu bar – both are drawn by `npx electron tools/build-mac-icons.js` from the logo's paths.
- **Title bar:** as on Windows and Linux the custom bar in the app's design; the system's traffic-light buttons sit inside it
  (`trafficLightPosition` 14/12, centered in the 40 px high bar), logo and name right next to them. In full screen
  macOS hides the traffic lights, then the bar moves to the left.
- **Menu bar and Dock:** closing the window keeps MeshUp running in the menu bar (with a one-time notice
  about it), a click on the Dock opens it again; ⌘Q quits.

## Calls

The call runs in the phone's CallManager (signaling, connection to the other side,
encryption); the computer is only microphone, speaker, camera and screen. It rings
on phone and computer – wherever the call is accepted, sound and picture run, and that can be switched in the middle of
the call. If the call runs on the phone, a slim bar at the top shows “Call on your
phone · Move here · End call”; the call view can likewise be shrunk to the bar
(Esc). Call buttons only exist if the app on the phone can do calls via the computer
(`calls` in the hello).

- **Audio** (`src/renderer/callaudio.js`, `callworklet.js`): AudioContext at 16 kHz, microphone with
  echo cancellation, noise suppression and automatic gain. An AudioWorklet encodes
  20 ms blocks as IMA ADPCM like the app; from the phone, the audio of each participant goes into its own
  jitter buffer (like `CallAudio.kt`/`JitterControl.kt`: 60 ms lead, up to 320 ms, concealment,
  draining the surplus in speech pauses) and is mixed; the levels show who is currently speaking.
  Ringing, ringback tone (425 Hz as in the app) and the beeping while reconnecting are generated with
  WebAudio.
- **Video** (`src/renderer/callvideo.js`, like `VideoSender.kt`/`VideoReceiver.kt`): one sender
  for your own picture – camera → WebCodecs H.264 (Constrained Baseline, Annex B, real time) in the
  size of the profile (to multiples of 16), SPS/PPS separately as `config` like MediaCodec in the
  app, fragments according to `VideoPackets.kt`. In a group video call the same picture goes once to the
  phone, which distributes it to everyone; the phone sends the profile along (the slowest route
  decides: 480×360 or, via mesh nodes, 320×240). Reception is per sender (`k` from `cv`)
  with its own VideoReassembler, decoder and its own congestion detection; keyframe requests and “please
  slow down” go via `callSignal {type, to}` to exactly this sender. Drawing uses the
  sender's rotation – camera pictures fill the area, shared screens (flag bit 2)
  appear in full with borders. Bitrate as in the app: on congestion (`callSlow`) or a dropped
  frame down to 70 % (at least a quarter), then slowly up again; keyframe on
  request at most once per second, otherwise every 2 s.
- **Group video** (`src/renderer/call.js`): grid as in the app – me first, then whoever is in,
  two tiles per row (4:3, as large as the area allows); a tile shows the picture
  or profile picture and name, a ring while speaking, and for me the mute icon. Whoever is still ringing
  or connecting is shown small below. It is started via a selection like `GroupCallDialog`
  (`callStart {chat, video, members}`; video calls with at most four, the phone double-checks),
  joined as before – whether with video is told by the state from the phone.
- **Screen sharing** (1:1 and group): `getDisplayMedia` → `ScreenPicker` in the main process
  (`session.setDisplayMediaRequestHandler`). On Wayland (`XDG_SESSION_TYPE=wayland` and
  `WAYLAND_DISPLAY`, like WebRTC) `desktopCapturer` shows the system's picker (PipeWire portal)
  and the chosen source applies directly – even if Electron then delivers both screen and window,
  there is never a second, custom picker there (`screenChoice`); on Windows and X11 you choose
  a screen or window in a custom dialog with thumbnails (the MeshUp window
  itself is not offered), on macOS 15+ in the system's picker. Encoding uses the
  screen profile derived from the camera profile (640×480 → longer side 1280, 12 fps, 1.2 Mbit;
  480×360 → 960/8/600 kbit; 320×240 → 720/6/300 kbit in 16 KiB fragments), aspect ratio like
  the source, flag bit 2, rotation 0; if the screen stands still, the last frame is repeated after
  200 ms. Plus `callCamera {on: true, screen: true}`; stopping (button, notice “You’re sharing
  your screen · Stop sharing” or from outside) switches back to the camera or off.
- **Main process** (`src/main/call.js`): audio and video go as plain messages instead of RPC
  between connection and interface (50 audio packets per second per participant). During a
  call Chromium does not throttle the interface and the system does not go to sleep; an incoming
  call shows the hidden window without stealing focus, makes it flash and announces itself
  as a system notification. Microphone, camera and screen are only granted to the app's own interface.

The formats must match Android exactly: `src/renderer/callcodec.js` contains ADPCM,
jitter buffer, video fragments, reassembler, congestion detection, bitrate control and the
screen profile;
`test/call-codec.test.js` checks them against vectors that `tools/call-vectors.js` generates from the
Kotlin sources of the app (`test/call_vectors.json`).

## Emergency alerts

The phone reports received emergency alerts with the event `sos` (running ones and those of the last hour;
fields as in `DesktopApi.sosJson`) and answers `sosAlerts` (state on connecting) and
`sosRespond` (`{sos, kind: 'seen'|'coming'}` – not `id`, that is the number of the request).

- **Main process** (`src/main/sos.js`): every new running emergency alert raises an alarm exactly once – show
  the window without focus, flashing, urgent system notification; ended ones not at all.
- **Interface** (`src/renderer/sos.js`): alert window above everything, and while an alert is running a
  red pill at the top that opens it again. Escape or “Close” hides it, the reply
  is sent end-to-end by the phone to the person in need.

Older phone versions do not know `sosAlerts` – the interface then simply shows nothing.

## Emojis

Picker and suggestions are in `src/renderer/emojipicker.js`, search, ranking, the `:` pattern and “Recently
used” without DOM in `src/renderer/emoji.js` (unit tests in `test/emoji.test.js`), the data in
`src/renderer/emojidata.js`. The same files run in the browser (part of `app.js`).

- **Data:** `tools/build-emoji.js` generates `emojidata.js` (checked in, 277 KiB, gzip 84 KiB) from
  [emojibase-data](https://emojibase.dev) (devDependency, 17.0.0 = Unicode Emoji 17.0): per emoji the
  fully qualified form as in `emoji-test.txt` (👍 without U+FE0F, as in the quick reactions), group,
  emoji version, name in English and German, shortcodes as in Slack (iamcal), GitHub and emojibase (`:bee:`,
  `:thumbsup:`/`:+1:`, `:joy:`, `:flag_de:`), keywords (CLDR annotations) in English and German and the
  five skin tones. The CLDR shortcodes (`:thumbs_up:`, `:daumen_hoch:`, `:biene:`) are derived by `emoji.js` from the
  names; umlauts also match without them (“kafer” finds the ladybug, “Marienkäfer”).
- **Groups** as in WhatsApp: Smileys & People, Animals & Nature, Food & Drink, Activities, Travel &
  Places, Objects, Symbols, Flags – preceded by “Recently used” (up to 32, uses with a half-life of 14
  days; the yellow base form is remembered, the chosen skin tone is added when displaying). Both
  and the skin tone are in localStorage (`emojiRecent`, `emojiSkin`); in the browser, “Log out” deletes them as well.
- **Only what the font can do:** the data contains everything up to Emoji 17.0. On first opening, the
  interface tests one new emoji per emoji version from 11.0 on a canvas (in color and as one glyph?) and
  hides newer versions; skin tones that only came later (🤝 from 14.0) fall back to the yellow
  form. A fixed limit fit nowhere: Noto Color Emoji on Linux is usually current (2.051 knows
  17.0), Segoe UI Emoji on Windows 11 lags one to two versions behind, Windows 10 stays at 12
  to 13 – fixed at 13, a lot was missing on Linux; fixed at 17, Windows showed empty boxes.
- **Ranking** of search and suggestions: exact shortcode, shortcode starts with it (shorter ones first), part
  of a shortcode (`:lady_beetle:` for “bee”), word in the name, keyword, from 4 characters also in the middle of the name
  (“Marienkäfer”); among equally good matches, recently used ones first.
- **`:` pattern:** before the `:` only start of text, whitespace, an opening bracket or quotation mark, or an emoji
  (`:bee::bee:` in a row), after it at least 2 characters from letters, digits, `_`, `+`, `-` – that way
  `https://…`, `12:30` and `word:word` stay silent. A list only appears if a match starts the way
  the typed text does (shortcode, part of it or word in the name, rank up to `MeshEmoji.PREFIX_TIER`), and not for
  uppercase letters – shortcodes are lowercase, `:Data` is a word preceded by a colon, Enter sends then. Enter
  only accepts such a match (or one chosen with ↑/↓), Esc closes and the typed text stays. Insertion uses `insertText` (Ctrl+Z, draft and
  send button as when typing); only the typed closing `:` replaces, pasting from the clipboard
  does not.
- **Emoticons** (`src/renderer/emoticons.js`, the same logic as `util/Emoticons.kt` in the app, shared
  table and cases in `app/src/test/resources/emoticon_cases.json`, unit tests in `test/emoticons.test.js`):
  `:)` → 🙂, `:D` → 😀, `<3` → ❤️ … as a whole word, as soon as a typed space or a line break
  completes it; on sending (`MeshEmoticons.finishField` in `send`, saving, scheduling, status) also whatever is still
  there. Not in code, links, `8:30`, `:Data`; Backspace right afterwards or Ctrl+Z brings the emoticon back.
  `attachEmojiSuggest` attaches it to every field with suggestions; an emoticon such as `:-P` shows no list there.
  Captions in the send dialog (`media.js`, completed per item on switching and on sending) and for the
  photo status (`photoStatusDialog`) use `MeshEmoticons.attach` directly.
  Pasted or pre-filled text (draft, editing) stays; the memory survives the redrawing
  of the input field as long as the text is the same. Can be turned off in the ⋮ menu (localStorage `emoticons`).

## Stickers

From level 35 of the phone (`phonecompat.js`, feature `stickers`); older phones send no `sticker` – then
stickers remain photos or files as before. So that the startup (in the browser `app.js`/`app.css`) hardly grows, only the
frame in the history lives there (`src/renderer/sticker.js`: space, emoji, pill, menu switch; two rules in `style.css`), the tabs
in the emoji picker, “Cut out subject” and the texts “Sticker” and “Cut out subject”. Everything else only arrives on
demand (`renderer/lazy.js`, on the computer likewise): the image in the history (`stickerview.js`, with the first visible sticker),
the remaining texts (`stickertexts.js` via `MeshI18n.add`), picker, view, menu items and packs including the contract
(`stickerpanel.js`), the editor (`stickereditor.js`), the computation for it (`stickermask.js`, unit tests in
`test/stickermask.test.js`), their styles (`stickers.css`) and – via `MeshLazy.file` – ONNX Runtime Web and lottie-web.

- **In the chat:** the phone sends stickers as a photo (kind 1) or file (kind 5: large animated WebP, Lottie) with
  `sticker {id, emoji, animated, lottie, pack, fav, ready, label}`. They are shown without a bubble, 160 px, transparent
  on the chat's background, time and check marks as a pill below; the fallback text is `label` from the network, otherwise
  “😀 Sticker”. The medium comes via `media` with `sticker: true` (remembered on disk on the computer like photos); if it is
  not on the phone yet (`ready: false`), the bubble shows the still image, asks once (the phone then downloads) and fetches it
  as soon as the message comes back with `ready: true`. Lottie (also gzipped like Telegram stickers) is played by `lottie_light` as SVG
  in a loop, only while the sticker is visible. Quotes and the reply bar show “😀 Sticker” (without a thumbnail),
  the chat list the text from the phone. Menu: reply, react, star, pin, forward, info, delete – nothing
  for photos (copy, save, as status); “Add to favourites” or “Remove from favourites” and “Add to sticker
  pack” (choose a pack or a new one) are loaded later into the open menu. Click: sticker large with emoji, pack and
  creator.
- **Shared packs** (level 39, `phonecompat.js` feature `stickerPacks`): pack messages (kind 12) carry `stickerPack
  {name, count, publisher, previews, added, ready}`; `sticker.js` (`stickerPackEl`) shows them as a card like contacts or
  events – the first stickers (via `media` with `pack: i`), “Sticker pack”, name, count and “Add” (`stickerPackAdd`;
  if the pack came as a file, the phone downloads it first – FILE_INCOMPLETE, then once more). Older phones only send the text
  “Sticker pack “Name””. Sharing only works on the phone (sticker tab, ⋮ on the pack).
- **Picker:** tabs Emoji | Stickers at the bottom of the emoji picker at the input field (the last open one stays remembered,
  `emojiPanelKind`). “Recently used”, favorites and the packs from the phone (`stickers`, images individually via
  `stickerMedia` – animated ones and Lottie with `still` as a still image, they play under the mouse). Search by emoji (without
  variants and skin tone) or by word via the emoji search (“Hund” → 🐶). A click sends (`stickerSend`) – as a reply
  if one is open; right-click: add to or remove from the favorites. The event `stickers` discards the list.
- **Creating** (`stickereditor.js`, like “Create sticker” in the app): choose an image, drag it in or paste it (Ctrl+V,
  on the computer also images copied in the file manager), or “Cut out subject” in the menu of a photo. Preview
  on a checkerboard; **Cut out** like the app: U²-Netp finds the subjects, MagicTouch cuts out each one at its seed points
  (areas above 0.5, up to three seed points each from the distance transform, best overlap, otherwise U²-Netp –
  `MeshStickerMask.autoMask`). A click into the image cuts out the subject there (MagicTouch; the first click after
  cutting out replaces, further ones add). Plus **crop** (free or square, `cropEditor` from `sendview.js`),
  **Eraser** and **Restore** with brush size, **White border**, undo (Ctrl+Z). “Next”: 512 × 512 with
  transparency, subject fitted with a small margin, WebP with decreasing quality down to 100 KiB (browsers without a
  WebP encoder such as Safari: PNG – the phone brings it to WebP 512 ≤ 100 KiB anyway); assign emojis, target (favorites,
  pack, new pack), then “Save” or “Send” into the open chat – `upload` (the sticker is small, one chunk
  via `api.rpc`) and `stickerCreate` (details from `MeshStickerMask.createParams`).
- **Models** (`src/renderer/models/`, license notices in `NOTICE.txt`): `u2netp_320_fp16w.onnx` (U²-Netp, 2.2 MB,
  input 1 × 3 × 320 × 320, RGB/255 with mean/std, output already sigmoid) and `magic_touch_512.onnx` (MediaPipe
  MagicTouch, 5.9 MB, 1 × 4 × 512 × 512: RGB/255 and as a fourth plane a circle with radius 5 around the tap). Both converted
  to ONNX, weights FP16, computed in FP32. Inputs: the whole image (or the crop) stretched to the square,
  scaled down smoothly (halving, then `imageSmoothingQuality: 'high'`), transparent areas on white. Whatever depends on
  this (files, sizes, normalization, steps of the automatic mode) is only in `MeshStickerMask.MODELS` and `AUTO`.
  Single-threaded in WebAssembly: cutting out a good 2–3 s, a click on the subject under 1 s.
- **ONNX Runtime Web** (1.30, MIT) and **lottie-web** (5.13, MIT) are devDependencies; `tools/vendor.js` copies the
  required files to `src/renderer/vendor/` (not checked in – `npm ci`/`npm install` via `postinstall`, `npm test`,
  `npm start`): `ort.wasm.min.js` (global `ort`), the Emscripten part `ort-wasm-simd-threaded.mjs` (via `import()`) and the
  WASM file (14 MB), plus `lottie_light.min.js`. electron-builder packs them with `src/**`; the web build copies them from
  `node_modules`. One thread, no worker, no proxy: without cross-origin isolation there is no `SharedArrayBuffer`, and
  the CSP allows no workers. The interface passes in the bytes of WASM and models itself
  (`env.wasm.wasmBinary`): on the computer the main process reads them (`api.assetBytes`, only `vendor/` and `models/` – the
  interface's CSP has no `connect-src`), in the browser `fetch` from its own server (with progress the first time).
- **CSP:** `script-src 'self' 'wasm-unsafe-eval'` – on the computer in `src/renderer/index.html`, in the browser in
  `server.js` in meshup_landing (and `tools/web-harness.js`). It only allows compiling WebAssembly (without it
  `WebAssembly.instantiate` fails because of the CSP); `eval` and `new Function` stay forbidden, lottie_light needs neither.

```bash
node --test test/stickermask.test.js test/phonesim-stickers.test.js   # computation (also with the real models), simulator
node tools/sticker-e2e.js --shots build-test/sticker-shots            # end to end: computer (Electron) and browser (web build)
node tools/phone-sim.js '<QR content>' --api 35 --stickers            # for trying out: stickers from “Lucas”, favorites, pack
```

## Language

The interface follows the system language: German if the system is set to German, otherwise
English (default). The texts are in `src/renderer/i18n.js` (`en` and `de`), the few
messages from the main process in `src/main/main.js`. Whatever comes from the phone (chat preview,
“last seen”, system messages) appears in the phone's language. A different language for
trying out: `npm start -- --lang=de` or `--lang=en-US`.

## MeshUp in the browser

The interface from `src/renderer` also runs unchanged or minimally adapted as an ordinary web page:
[`https://meshup.3xd.eu/web/`](https://meshup.3xd.eu/web/), without installation, installable as a PWA. Instead of
preload and main process, `src/web` provides the same `window.meshup` interface (functions as
in `src/preload.js`); protocol and cryptography are the same code as on the computer (`src/shared`).

```bash
npm run build:web                  # → ../../meshup-landing/web (index.html, app.js, app.css, worklets, sw.js, manifest, icons)
node tools/build-web.js --out <folder> --relay wss://mein-node.example/ws   # a different mesh node as the default
node tools/web-e2e.js --dir "$PWD/build-test/web-e2e" --shots build-test/web-e2e/shots  # end to end (ports 47490, 9390)
node tools/web-live.js             # own mesh node + page for trying out with a real phone/emulator
```

**How the phone reaches the browser.** Browsers can neither listen nor do TCP. The browser therefore logs in
to the mesh node via WebSocket (`wss://mesh-node1.3xd.eu/ws`, control connection `MSHR` 0x01 with its own
key, see [meshup_node/README.en.md](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.en.md#websocket-meshup-in-the-browser)) and watches the
paired phone; the phone (from level 9) watches the browser over its connection to the node, which exists
anyway. Once the browser is there, the phone requests a tunnel (`connect`), both open the data connection
(`MSHR` 0x02 + token), and inside it runs the **unchanged MSHD protocol** – the phone is the Noise initiator
as on the local network; pairing, requests, events and keepalives are the same. The browser's QR code
has no addresses, but `r=1` (“via node”) instead. Reload, network change, dead spot: the browser logs in again by
itself, the phone sees that immediately and builds a new tunnel. The phone must have “Mesh nodes” turned on
and use the same node (default `mesh-node1.3xd.eu:47480` = `wss://mesh-node1.3xd.eu/ws`).

**What is different from the computer:**
- Its own key in the browser, if possible **non-exportable** (WebCrypto X25519, only `deriveBits`) in
  IndexedDB – the page can use it but not read it out; Diffie-Hellman with it runs asynchronously
  (`writeMessageAsync`/`readMessageAsync` in `src/shared/noise.js`, the same steps as synchronously). Browsers
  without WebCrypto X25519 get a raw key, likewise only in IndexedDB. Device name for the phone,
  e.g., “Browser (Firefox, Linux)”; under “Linked devices” with a globe and “Via mesh node”.
- **Only one tab** holds the connection (Web Locks; the node knows only one control connection per key). A
  second tab shows “MeshUp is open in another tab – Use here”; that takes over the connection,
  and the first one then shows the same notice.
- Drafts survive reloading (localStorage), as do the interface's settings; loaded photos,
  videos and files stay **only in memory** (files at most 128 MiB, large ones go away again right after “Save”;
  images at most 64 MiB – oldest out first) – none of it in IndexedDB. Only profile pictures (their identifier
  carries the checksum of the image) stay across reloads in Cache Storage (`meshup-web-avatars`, at most 400,
  `src/web/avatars.js`); “Log out” deletes them as well. Videos and music play as soon as they are completely loaded (on the
  computer already while loading).
- **Small startup:** emoji data, audio and video of the calls, the map, the QR code (only for pairing) and the stickers
  (picker, editor, ONNX Runtime including WASM, models, lottie-web – see [Stickers](#stickers)) are in separate files and
  only arrive on first use (`renderer/lazy.js`, `tools/build-web.js`); the WASM file and models are not in the
  service worker's shell (only those who cut out load them), the WASM file lies precompressed next to it. X25519 comes without the
  rest of `@noble/curves/ed25519.js`. The server delivers precompressed `.br`/`.gz` versions (created at build time) with
  an ETag from the content; the service worker stores the shell once per version.
- Files: picking, drag & drop, pasting images; dropped files are read chunk by chunk when
  sending. “Save as …” and “Open” become browser downloads (images, PDFs and videos it opens in a
  new tab).
- Notifications via the Notification API – only after permission; the page asks subtly at the bottom left
  (“Turn on”/“Later”). The same rules as on the computer: one per chat (tag `chat-…`, announces itself again
  when replaced), read on the phone it disappears. Counter in the tab title and, as an installed app, on the icon
  (Badging API).
- **Calls** run with the same code as on the computer (getUserMedia, AudioWorklet from `callcodec.js` and
  `callworklet.js`, WebCodecs with `MediaStreamTrackProcessor`), that is, in Chrome, Edge, Brave and other
  Chromium browsers – voice and video call including screen sharing (the browser does the picking). Firefox
  and Safari do not have `MediaStreamTrackProcessor` in the window: there the buttons are locked and say
  “not available in this browser” (the same lock as with an app that is too old). During a
  video call the screen stays on (Screen Wake Lock).
- **Wake-up call:** a POST to the phone's push address does not work from the browser (the CSP only allows the
  mesh node, push servers rarely answer with CORS). The browser asks the node instead
  (`{t: "wake", push}`, [meshup_node/README.en.md](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.en.md#wake-ups-for-the-browser)); the intervals are
  the same as on the computer (`src/shared/wake.js`). If the node may not wake at this address (host not
  allowed), the browser confirms `{t: "pushOk", push: null}` to the phone – the phone then keeps the connection
  as without push instead of falling asleep.
- No notification area, no automatic updates (the code comes fresh from the page on every load), no
  autostart.
- **Log out** (menu ⋮): the phone gets `{t: "unlinked"}` and forgets the browser (from level 9), after which
  the browser deletes everything: IndexedDB (key, phone), localStorage, the service worker's cache. Reloaded,
  it has a new key and shows a new QR code.
- PWA: `manifest.webmanifest`, service worker (`sw.js`) only for the app shell – network first, the cache only without
  a network; messages and files run over the WebSocket and never end up in a cache.
- Mesh node: default at build time (`--relay`), for testing `?relay=ws://127.0.0.1:…/ws` (ws:// only for localhost,
  only for this visit, not remembered). The page's CSP must allow the node (see `web/README.en.md` in meshup_landing).

**Computer on the go (preview).** The same route also works for MeshUp on the computer: with
`MESHUP_RELAY=mesh-node1.3xd.eu:47480` it additionally logs in to the mesh node (via TCP), the QR code carries
`r=1` next to the addresses, and a phone from level 9 connects through a tunnel if it does not find the computer on the
local network. A switch in the interface is still missing.

## Security

- **End-to-end:** between phone and computer or browser, Noise_XX_25519_ChaChaPoly_SHA256 with
  the prologue `MeshUp-desktop/1` always runs. In the tunnel the mesh node only passes ciphertext through; it sees which
  keys are connected, who watches whom (only reported mutually) and when tunnels are created – no
  content. For wake-up calls from the browser it sees the phone's push address (just as FCM sees the token anyway).
- **Pairing only with a current secret:** 16 bytes from the QR code, valid for ten minutes, pairs exactly one
  phone; after that only its key counts. All others get `{t: "rejected"}`. The browser only accepts
  tunnels after this handshake.
- **Keys:** on the computer encrypted via the system's keychain (Electron `safeStorage`), in the
  browser non-exportable in IndexedDB (see above) – never in localStorage, never on the network.
- **Code from the page:** MeshUp in the browser loads its code from `https://meshup.3xd.eu` on every visit. Whoever
  controls the page (or the server) controls the code – that is the case with every web app. The
  interface says so on the pairing page and in the menu (“code from …”); anyone who does not want that uses the
  Electron app. The code is built readable (not minified) and states its version (`<meta name="meshup-version">`).
- **Strict CSP, no inline scripts, nothing foreign:** everything is under `/web/`, connections only go to
  our own mesh node; the complete CSP is in `web/README.en.md` in meshup_landing. The node additionally checks the
  origin of the WebSocket connections.
- **Other people's or shared computers:** log out after use – that deletes key, pairing,
  settings, drafts and the cache in this browser, and the phone forgets the browser. On the phone,
  every linked computer or browser can be logged out at any time under “Linked devices”.

## Tests and tools

```bash
npm test                                   # Noise, pairing, RPC, updater, app menu and autostart on Linux (.desktop file, escaping, idempotence), call formats and waveform against the app, emergency alerts, video streaming, shared protocol code (Node and browser), web build, no “null” as text in the interface, emoji search and “:” pattern
npm run build:web                          # build MeshUp in the browser (→ ../../meshup-landing/web)
node tools/web-e2e.js --shots /tmp/shots   # MeshUp in the browser end to end: local mesh node, page with CSP, simulated phone via the node
node tools/proxy-e2e.js [--shots <folder>]  # proxy: Node and Chromium only through a test SOCKS5 proxy, Settings → Proxy, test, off/on (ports 47627, 9485, 9486)
node tools/web-live.js                     # own mesh node + page for trying out with a real phone (emulator: mesh node 10.0.2.2:47580)
node tools/serve.js --addr 10.0.2.2:47475  # server without a window, e.g. for the Android emulator
node tools/phone-sim.js '<pairing link>'   # simulated phone with sample chats and polls
node tools/phone-sim.js '<link>' --incoming --video  # … that calls by video after 3 s (echo)
node tools/phone-sim.js '<link>' --incoming --video --group  # … group video call (echo per participant)
node tools/phone-sim.js '<link>' --old      # … with the first desktop version of the app (level 1)
node tools/phone-sim.js '<link>' --api 16   # … with level 16: media, links and docs per chat, call list, edit profile
node tools/phone-sim.js '<link>' --api 18   # … with level 18: post video and photo statuses, status privacy
node tools/phone-sim.js '<link>' --api 19   # … with level 19: trim videos (status and sendMedia)
node tools/phone-sim.js '<link>' --api 20 --stories  # … with level 20 and other people's statuses: from the status into the chat
node tools/phone-sim.js '<link>' --silent-after 5 --keys sim.key  # … that falls silent after 5 s
node tools/call-e2e.js --shots /tmp/shots  # calls end to end: invisible MeshUp + simulated phone
node tools/voice-e2e.js --shots /tmp/shots # voice messages end to end (speech as a fake microphone)
node tools/phone-sim.js '<link>' --sos     # … that reports an emergency alert after 2 s (ends after one minute)
node tools/sos-e2e.js --shots /tmp/shots   # emergency alerts end to end (ports 47515 and 9373)
node tools/video-e2e.js --shots build-test/shots  # videos in the chat end to end (videos from ffmpeg)
node tools/music-e2e.js --dir "$PWD/build-test/music" --shots build-test/shots  # music in the chat: formats, seeking, one audio source, saving (ports 47556, 9414)
node tools/poll-e2e.js --dir "$PWD/build-test/poll" --shots build-test/shots  # polls: discard?, details live, duration, ending (ports 47545, 9403)
node tools/locreq-e2e.js --dir "$PWD/build-test/locreq" --shots build-test/shots  # request live location: share, confirm on the phone, decline, expiry, older app (ports 47547, 9405)
node tools/notify-e2e.js --dir "$PWD/build-test/notify" --shots build-test/shots  # notifications with a round profile picture, no backlog, one per message, read on the phone → closed and counter 0, blue check marks of own messages (ports 47525, 9383)
node tools/story-e2e.js --dir "$PWD/build-test/story" --shots build-test/shots  # status quote opens the status (ports 47565, 9423)
node tools/feed-e2e.js --dir "$PWD/build-test/feed" --shots build-test/shots  # feed (levels 62 to 65): timeline, cards, reactions, comments, hashtags, people, posting, sharing, card in chat, editing, mentions, GIF, trimming a video (needs ffmpeg), notifications, search, follow requests, “Follow me” link, settings, share with comment, draft, blocking, video in the card, polls, “Post later” and “Scheduled”, high-quality photos, older app (ports 47562, 9562)
node tools/feed-web-e2e.js --dir "$PWD/build-test/feed-web" --shots build-test/shots  # feed in the browser: web build under the CSP via a local mesh node, incl. poll, scheduling with a photo, high-quality photo as blob (ports 47492, 9392; fresh --dir, otherwise the browser is already paired)
node tools/story-media-e2e.js --dir "$PWD/build-test/story-media" --shots build-test/shots  # status: sound and saving; readable on light content – white photo and video with gradient and shadow, light text statuses with dark font and dark icons (ports 47512, 9512)
node tools/story-editor-e2e.js --dir "$PWD/build-test/story-editor" --shots build-test/shots  # status editor (level 68): text, fonts, effects, emoji, sticker, photo, drawing, bin, keyboard, canvas, weather, music, discarding, video; image sent compared with the preview; older phones (67, 39) (ports 47647, 9647)
node tools/card-e2e.js --dir "$PWD/build-test/card" --shots build-test/shots  # contacts and events as cards, save, open (ports 47555, 9413)
node tools/msginfo-e2e.js --dir "$PWD/build-test/msginfo" --shots build-test/shots  # message info: reason and delivery route, clock on the bubble (ports 47575, 9433)
node tools/panel-e2e.js --dir "$PWD/build-test/panel" --shots build-test/shots  # scroll long lists on the right and left (group info and the like), also at 820 × 560 (ports 47585, 9443)
node tools/dayfloat-e2e.js --dir "$PWD/build-test/dayfloat" --shots build-test/shots  # floating date while scrolling: appears, gives way to the separator, fades out (ports 47576, 9434)
node tools/scroll-e2e.js --dir "$PWD/build-test/scroll" --shots build-test/shots  # bottom stays at the bottom: opening and reopening with link previews, map and photo (images immediately and delayed), measured per frame; image space of the link card; content growing later and a different font; counterchecks scrolled up, “load older”, new messages, chat switch; --app <folder> against an older state (ports 47657, 9517)
node tools/composer-e2e.js --dir "$PWD/build-test/composer" --shots build-test/shots  # microphone ↔ send button as in Element X: typing, emoji, sending, draft, editing (ports 47595, 9453)
node tools/format-e2e.js --dir "$PWD/build-test/format" --shots build-test/shots  # formatting as in WhatsApp: bubble, quote, chat list, Ctrl+B/I/Shift+X/M, format bar, notification without markers, XSS as text (ports 47615, 9473)
node tools/desktopentry-e2e.js --dir "$PWD/build-test/desktopentry" --shots build-test/shots  # app menu and autostart on Linux: invisible as if from an AppImage (dummy, XDG_DATA_HOME/XDG_CONFIG_HOME in the test folder) – .desktop file, icons, switches under Settings → General, autostart file, start with --autostart, moved AppImage, second start, turning off (ports 47625, 9483)
node tools/audio-e2e.js --dir "$PWD/build-test/audio" --shots build-test/shots  # audio devices: list with system default, playback device for <audio>/<video>, new Audio() and AudioContext, back to default, selected microphone, “not connected” with fallback, test microphone, test sound (ports 47735, 9593)
node tools/motion-e2e.js --dir "$PWD/build-test/motion" --shots build-test/shots  # motion: chat switch (remembered position, placeholders), new messages, check mark/reaction without rebuilding, chat list (FLIP), menu ⋮, panel, dialog, “Scroll to bottom”, “reduced motion”, switch “Animations”, narrow window; image sequences light/dark (ports 47635, 9493)
node tools/gif-e2e.js [--shots build-test/shots]   # GIFs: as video silently in a loop, GIF files animated (fileInfo/fileChunk), file row without a thumbnail while on its way, redrawing without new requests, full screen, photos scaled down (preview), overview appends pages (ports 47931, 9931)
node tools/perf-bench.js --dir "$PWD/build-test/perf" [--app <older desktop folder>]  # performance: chat list, chat switch, events and scrolling in a long history (600 messages) – main-thread time, layouts, new elements (ports 47640, 9640)
node tools/mention-e2e.js --dir "$PWD/build-test/mention" --shots build-test/shots  # mentions in groups (level 21): “@” in the chat list, bubble with own names and a stronger own mention, click → chat with info, suggestions above the field (“@all” first, without me, filtered; Enter/Tab/click without sending, Esc), Backspace deletes it entirely, sending/editing with mentions, draft, no “@” in a one-to-one chat or with an older app, light/dark (ports 47665, 9525)
node tools/emoji-e2e.js --dir "$PWD/build-test/emoji" --shots build-test/shots  # emoji picker and “:” suggestions: search, categories, recently used, skin tone, keyboard, :bee → 🐝 without sending, :bee: immediately, nothing for 12:30/URLs/:Data/:data (Enter sends), Esc leaves the word, editing, status, reactions, light/dark (ports 47645, 9503)
node tools/emoticons-e2e.js --dir "$PWD/build-test/emoticons" --shots build-test/shots  # emoticons → emojis: space/Shift+Enter, sending at the end, Backspace and Ctrl+Z bring it back, nothing in links/8:30/code, :-P and :Data without suggestions, :bee: once, redrawing, editing, text status, captions (send dialog, photo status), switch in the ⋮ menu (ports 47571, 9571)
node tools/memberinfo-e2e.js --dir "$PWD/build-test/memberinfo" --shots build-test/shots  # info about a group member (level 26): admin's menu with “View info”, without admin directly, not for me or anonymous ones, name/picture at the sender and mention → info, “Message” with and without a one-to-one chat, no chat when viewing, WhatsApp group with and without management, “Back” with search and position, Esc, chat switch, level 21 as before, light/dark (ports 47571, 9571)
node tools/netmember-e2e.js --dir "$PWD/build-test/netmember" --shots build-test/shots  # members in groups (level 22): number of all (memberCount) and “… and 1194 more”, search from 15 members (without accents, number, no matches, order), menu on the member (message, remove, ban with a reason), circle, reloading with the search kept, unban, revoke invitation, errors of the bridge as a notice, add from the contacts or by identifier, MeshUp group with search, older app without management (ports 47552, 9552)
node tools/netavatar-e2e.js --dir "$PWD/build-test/netavatar" --shots build-test/shots  # profile pictures in WhatsApp groups: at the sender (voice message too) and for the participants in the group info, initials without a picture, older app as before (ports 47548, 9548)
node tools/chatmenu-e2e.js --dir "$PWD/build-test/chatmenu" --shots build-test/shots  # chat menu in the chat list: right-click with the mouse, arrow on hover, keyboard, entries per kind of chat (also via a bridge), every action with its request and a specifically updated row (FLIP when pinning), confirmations, deleting the open chat, older app grayed out (ports 47310, 9310)
node tools/build-emoji.js                  # regenerate src/renderer/emojidata.js from emojibase-data (after an update; --check only checks)
node tools/screens.js --out build-test/screens-out  # screenshots for the landing page: demo data, 1440 × 900 at 2×, de/en, light/dark (ports 47596, 9406); --scenes "chat group gallery menu send crop statusvideo settings settings-chats profile calls" includes further areas
node tools/phone-sim.js '<link>' --videos  # simulated phone with videos in the chat “Mama”
node tools/call-vectors.js                 # regenerate test/call_vectors.json from the Kotlin sources
```

`tools/call-e2e.js` starts MeshUp invisibly with a fake camera and microphone (ports 47495 and
9353, changeable with `--port`/`--debug-port`), pairs a simulated phone with `calls: 1` and
plays its CallManager: call states, audio as a sine wave, video as H.264 from ffmpeg – in a
group video call three senders, each with its own stream. Checks are made on the wire and via the
DevTools protocol – what the computer sends (decodable audio with level, keyframes with
SPS/PPS, shared screen with flag bit 2 in the size of the profile), what it plays and
draws (per sender, shared screens fitted in), where signals go (`to`) and whether it
follows the controls. Screen sharing runs via Chromium's test source instead of a real
screen (`MESHUP_FAKE_SCREEN=1`) and without `--use-fake-ui-for-media-stream` – that way
camera, microphone and screen go through the app's real permission handling.
`tools/call-vectors.js` needs a JDK and the Kotlin compiler from the Gradle cache.

`tools/web-e2e.js` (ports 47490 and 9390, mesh node and WebSocket on free ports) builds the page, serves
it with the strict CSP and loads it in an invisible Electron window as an ordinary web page – without
preload (`tools/web-e2e-window.js`). The simulated phone logs in to the node via TCP like the app and
connects through tunnels. Checked: QR code and notices, non-exportable key in IndexedDB,
pairing, chat list, sending and receiving, voice and video call (Chromium simulates microphone and camera,
echo from the phone), notification, downloading an image, a file (2 MiB in chunks) and a voice message (menu “Save
as …”, Ogg from ffmpeg), reload → connected
again without the secret, draft stays, wake-up call via the node, second tab with “Use here”, logging out
(phone gets `unlinked`, new key, nothing stored anymore), no errors in the page.
`tools/web-live.js` starts mesh node (TCP 47580 on all addresses, WebSocket 47583), page (47590) and, with
`--window`, an invisible window, controllable via `http://127.0.0.1:47591` (`/state`, `/run`, `/shot`) – this is
also how the test with the real app in the emulator ran (mesh node in the app set to `10.0.2.2:47580`, pairing link
as a deep link).

`tools/voice-e2e.js` (ports 47535, 9393 and 9394) uses a speech recording as the microphone
(`--audio`, otherwise espeak-ng or tones from ffmpeg) and shows voice messages with a new, an old
(48 bars) and no waveform. It checks that old and missing ones are recomputed after loading the audio file
exactly as under Node, that the bubble is built as in WhatsApp (width, profile picture on the left or
right, duration and time below, color of the microphone per state including `voice.heard`, speed pill instead of the picture,
group with the senders' initials), that the progress runs per frame, dragging seeks and the
sent waveform matches the sent recording; plus `played` on the first playback of an
unheard message and the red exclamation mark of unsent messages (`retry`, deleting),
“Save as …” in the menu (same bytes, valid Ogg/Opus according to ffprobe, name as in the app, walkie-talkie message yes,
“View once” no; without a dialog in `<dir>/saved`) and the header of the conversation: “recording audio…”,
afterwards, without an online status, only the name – not “null”. In
an anonymous group it records with shortened limits (notice, sent by itself, fixed 16 kbit/s
according to ffprobe); `--anon-full` records the real 3 minutes and checks that the Ogg fits into one
envelope. With `--before --root <older state>` it
only records there and takes screenshots (before/after comparison).

`tools/video-e2e.js` (ports 47555 and 9413) generates short videos with ffmpeg (H.264 + AAC, a
tall one, one without sound, a long one with a fixed bitrate) including thumbnails and hands them out via the
simulated phone in chunks like `DesktopApi.kt` – some slowly, one only after the phone
has “downloaded” it. Checks are made via the DevTools protocol and on the wire: playback in the bubble
(`currentTime` increases, size stays), seeking by mouse and keyboard, Space, sound, only one video
at a time, continuing while the list is redrawn, pausing when scrolled away, handover to the
full-screen view (the same element, same position) and Escape, streaming (plays after a few of
many chunks, progress, seeking to the end while loading, afterwards in the cache, every
chunk only once), canceling (no further chunks, half file gone), GIF-like ones (detected by itself and
reported by the phone), album and quote; plus that the “Scroll to bottom” button covers nothing (reply and
edit bar, send card, scheduled messages, pin bar).
Real full screen is only requested – the invisible window stays invisible. Videos and
data folder are under `build-test/` (not under `/tmp`, which lives in RAM) and are
deleted afterwards, except with `--keep` or a custom `--dir`.

`tools/music-e2e.js` (ports 47556 and 9414) generates audio files with ffmpeg – MP3 with tags and cover,
WAV with 16 and 24 bits, FLAC, Ogg Opus and Vorbis, M4A, WMA – and checks the audio bubble: tags or
file name, cover (`cover` and `thumb`), playback of every format, seeking by mouse and keyboard,
speed, notice for WMA, loading via the phone, only one audio source (voice message, video),
“Save as …” and “Open” without a dialog (`MESHUP_SAVE_DIR`, `MESHUP_OPEN_LOG`) and the player in the
send dialog.

For tests without a visible window: `MESHUP_DATA_DIR` (separate data folder),
`MESHUP_SCREENSHOT=file.png` (screenshot, then quit), `MESHUP_PORT`,
`MESHUP_EXTRA_ADDR` (additional address in the QR code), `MESHUP_PRINT_PAIRING=1` (print the
link), `MESHUP_OPEN_CHAT=<id>` (open a chat after connecting), `MESHUP_HIDDEN=1`
(never show the window, drawing happens offscreen – for controlling via `--remote-debugging-port`),
`MESHUP_NO_TRAY=1` (no icon in the notification area), `MESHUP_NOTIFY_LOG=file.jsonl` (do not show
notifications but write them as JSON lines into the file, the profile picture as a PNG next to it, plus
`{t: 'close'}` on closing and `{t: 'badge'}` for the counter on the icon – without this variable an
invisible run shows none; test runs never set the counter on the dock), `MESHUP_OPEN_LOG=file.jsonl` (do not open files with
the default app but write their path as a JSON line), `MESHUP_SAVE_DIR=<folder>`
(“Save as” without a dialog into this folder), `MESHUP_FAKE_SCREEN=1` (screen sharing with a
test image instead of a real screen, without the system's picker) as well as `MESHUP_NO_UPDATE=1` and
`MESHUP_UPDATE_URL` (see Automatic updates). The phone also accepts the pairing link
as a deep link (`adb shell am start -a android.intent.action.VIEW -d '<link>'`).

## Protocol

The same as in the Android app (`desktop/DesktopLink.kt`, `DesktopBridge.kt`):

- QR code: `meshup://link?k=<key>&s=<secret>&a=<host:port,…>&n=<name>&v=1`
  (Base64url). The secret is valid for ten minutes and pairs exactly one phone. `r=1`: also reachable via the
  mesh node (MeshUp in the browser: only `r=1`, without `a`; phone from level 9).
- The phone connects via TCP (default port 47475) – or through a tunnel via the mesh node – and
  sends `MSHD` 0x01.
  Then follows Noise_XX_25519_ChaChaPoly_SHA256 with the prologue `MeshUp-desktop/1`; every
  Noise message is `u16 length | bytes`. Message 2 carries `{name, app, version, api,
  appVersion, kind?}` (`kind: "browser"` for MeshUp in the browser), message 3 `{name, secret|null, version, calls, api, appVersion, push}`
  (`calls` = 1: calls via the computer; for the remaining fields see Connection to the phone).
  Without a valid secret only the already paired phone is accepted; all others get
  `{t: "rejected", reason}` before closing.
- After that JSON in encrypted chunks (`u16 length | ciphertext`, plaintext
  `flag | ≤ 60000 bytes`, bit 0 = last chunk, at most 16 MiB per message).
- Requests `{id, t, …}` → response `{id, ok, …}` or `{id, ok: false, error, code}` (`code`
  from level 4, e.g. `UNKNOWN_REQUEST`; older apps only send the text).
  Methods (phone: `desktop/DesktopApi.kt`):
  - Reading: `profile`, `chats`, `avatar`, `open`, `close`, `more`, `around`, `media` (image,
    voice message, link, preview and map image; with `card: true` the vCard or ICS of a
    card message including the file name), `search`, `chatInfo`, `contacts`, `info`,
    `votes`, `reactors`, `fileInfo`, `fileChunk` (with `wait`: prioritize a chunk that the phone itself is still
    downloading and wait briefly for it – for streaming; older apps answer immediately with an error,
    then the computer asks again after one second)
  - Writing: `send`, `react`, `read`, `played` (voice message played here), `typing`,
    `edit`, `delete`, `forward`, `retry`, `poll` (from level 6 with `endsAt`), `vote`, `pollClose`
    (end your own poll, level 6), `locationRequest`, `locationDecline` and `locationShare
    {message, duration}` (request for the live location, level 7; response `started` or `confirmOnPhone`),
    `chatSet` (pin, mute, favorite,
    disappearing messages), `clearChat`, `deleteChat`, `block`, `startChat`, `createGroup`, `group`
    (rename, add, remove, admin, leave), `broadcast` (create a broadcast list,
    rename it, add and remove recipients, delete it), `download` (download a file to the phone)
  - Files from the computer: `upload` in chunks (≤ 4 MiB each, `{upload, name, offset, data}`), then
    `sendMedia` (photos/videos as an album in the chosen quality, files individually; continues on the
    phone, progress as an event), `sendVoice` (Opus in WebM → Ogg)
  - Status: `stories` (own ones with `views`/`likes`, others' with `liked`, `muted` per contact),
    `storyMedia`, `storySeen`, `storyReply`, `storyPost`, `storyDelete`, `storyViews` (`liked` per
    view), `storyLike {story, liked}`, `storyMute {key, muted}`; replies to a status
    carry `storyId` and `storyGone` (expired, deleted or not visible) in the message
  - Calls (only with `calls` ≥ 1 in the hello): `callStart {chat, video, members?}` (group: who
    is called), `callAccept {camera}`, `callDecline`, `callHangUp`, `callJoin {chat}`,
    `callTake`, `callTransfer`, `callMute {muted}`, `callCamera {on, screen?}` (`screen` = the
    shared screen instead of the camera), `callSignal {type, to}` (8 = keyframe, 9 = lower the
    bitrate; in a group call to sender `to`). Audio and video without `id`: `{t: "ca", d}` (u16 seq |
    ADPCM block) and `{t: "cv", f: […]}` (all fragments of one frame; shared screen with
    flag bit 2)
  - Level 16 – media of a chat, call list, own profile (as in the app):
    - `gallery {chat, tab, beforeTime?, beforeId?, limit?}` → `{chat, items, more, counts?}`: “Media, links and
      docs” of a chat (`tab` = `media` photos and videos, `docs` other files, `links` messages with a
      link preview – a photo with a link is in both), without deleted items and “View once”. Newest first
      by (`time`, `id`), `limit` 60 (at most 200); the next page starts after `time`/`id` of the last
      entry (`beforeTime`/`beforeId`), `more` = there are older ones. Every entry is the message as in `open`
      (`id`, `kind`, `time`, `outgoing`, `sender`, `image`, `file`, `link`, `album` …) including `chat`. `counts` =
      `{media, docs, links, total}` only on the first page (`total` = the number next to “Media, links and docs”).
      Images, thumbnails, link images and files as in the chat via `media`, `fileInfo`, `fileChunk`,
      `download` – for messages of any chat. Errors: `CHAT_MISSING`, `CHAT_NOT_FOUND` (also chats that the
      chat list does not show), `BAD_REQUEST` (unknown tab)
    - `calls {limit?}` → `{calls: [{id, chat, peerKey, title, avatarId, group, network, netLabel, outgoing,
      status, missed, video, time, sec}]}`: call list as in the “Calls” tab, newest first (`limit` 100,
      at most 300). `status` = `answered`, `missed` (incoming, missed), `unanswered` (outgoing, no
      answer), `declined` or `failed`; `missed` = incoming and not accepted (red); `chat` = the chat to
      open (one-to-one chat, group or network chat), null if it no longer exists; `peerKey` only for
      one-to-one calls with MeshUp contacts; `network`/`netLabel` for calls in another network (calling back
      only on the phone); `time` start in ms, `sec` duration
    - `profileSet {name?, about?, avatarUpload?, avatarSize?, avatarRemove?}` → `{}`: own profile as in the
      app's profile editor (name at most 64, about at most 140 characters, trimmed; to contacts and your own
      devices). The profile picture comes beforehand via `upload` (`avatarUpload` = its ID, with `avatarSize` the
      phone checks whether it has arrived completely); the phone center-crops non-square images – it is better for
      the computer to crop itself. Afterwards the event `profile` arrives (with a new `avatarId`). Errors: `NAME_EMPTY`,
      `UPLOAD`, `IMAGE`, `BAD_REQUEST` (`avatarUpload` and `avatarRemove` at the same time); on an error nothing
      changes
  - Level 17 – new chat also with contacts in a network: `startTarget {target}` → `{chat}` with the ID of a target from
    `forwardTargets`; an existing chat stays, a MeshUp contact gets theirs on the phone, a contact in a
    network via the bridge (create_dm, at most 15 s) – the same route as when forwarding. Errors `BAD_REQUEST`,
    `CHAT_NOT_FOUND`, `START_FAILED` (with the bridge's reason)
  - Level 18 – create a status on the computer as in the app (phone: `desktop/DesktopStories.kt`):
    - Video status: `storyPost {upload, size, caption?, alsoNet?, mime}` with `mime` = `video/…` (or a file whose
      header is a video: MP4, MOV, 3GP, WebM, AVI) → `{story}`. The phone takes the same route as for a video chosen
      in the app: convert (720p), cut anything longer than 30 s (90 s since level 19) to the beginning (there is no
      error for long videos), thumbnail, to everyone who may see the status, with `alsoNet` also as a status in the
      bridge's network. The response only comes once it has been distributed – converting takes time, so wait a long time (minutes);
      if the connection breaks before that, it is still finished and appears with the event `stories`. On the phone
      the notification “Preparing status …” with “Cancel” runs meanwhile. Errors: `VIDEO` (not readable),
      `SEND_FAILED` (failed or canceled on the phone – then “Canceled”), `UPLOAD`. Photos (`mime` `image/…`
      or none) as before. Older phones would read a video as a photo (`IMAGE`) – hence the feature `storyVideo` in
      `phonecompat.js`
    - In the profile (without a level of its own) `storyVideoMaxMs` = 30000 (90000 since level 19): this is the maximum
      length of a video status, for the notice “Videos are cut to the first … seconds”
    - `storyPrivacy` → `{mode, except, only}`: “Status privacy” as in the app, `mode` = `contacts` (“My
      contacts”), `except` (“My contacts except …”) or `only` (“Only share with …”); both lists (keys of the
      contacts) always come, just as the phone has stored them
    - `storyPrivacySet {mode, except?, only?}` → `{}`: stored as in the app and synchronized with your own
      devices. Only the list of the chosen mode counts (the other one stays); if it is missing, the stored one stays.
      Offered are the stored contacts that are not blocked – the same as in `contacts` without `blocked`,
      hence names and pictures; other keys are dropped unless they were already in the list. Empty is allowed
      (“Only share with …” without a selection: nobody). Contacts in other networks are not part of it – there the
      network's status privacy applies. Errors: `BAD_REQUEST` (unknown mode, list not an array). There is no
      event – the computer asks anew when the status editor opens
  - Level 19 – trim videos as in the app (phone: `desktop/DesktopVideoTrim.kt`), without a new request, only fields:
    - `storyPost` with a video and the videos (`as: "video"`) in the `items` of `sendMedia` take `trimStartMs` and
      `trimEndMs`: start and end of the section in ms in the source video, each optional, numbers (fractions are
      rounded). Without a start from 0, without an end up to the finish – for a status at most 90 s from the start. The phone
      checks against the length it measures itself: 0 ≤ start < end ≤ length (an end up to 500 ms beyond counts as
      the end – browsers measure differently), for a status end − start ≤ 90000. Errors: `BAD_REQUEST` (invalid, not a number,
      trim on a photo or a file), `VIDEO` (length not readable). `sendMedia` checks all items before
      anything is sent; `storyPost` discards the upload on an error
    - Cutting works as in the app: status converted (720p) and trimmed; in the chat, at a converting
      quality level, while converting, in `original` without quality loss (only the end removed: repacked; with a start, only the
      piece up to the next keyframe re-encoded). Without the fields as before (status: the first 90 s, chat: all of it)
    - In the profile `storyVideoMaxMs` = 90000: status videos up to 90 s
    - Older phones skip the fields and send the whole video (status: its beginning) – hence the feature
      `videoTrim` in `phonecompat.js`; only offer trimming from this level on
  - Level 20 – from the status into the chat as in the app's viewer (phone: `desktop/DesktopStories.kt`): `storyChat
    {story}` → `{chat}`, the chat with the author of someone else's status (`ChatRepository.chatForStory`) – for
    MeshUp contacts the one-to-one chat (created if needed), for statuses from another network the one-to-one chat there (created
    via the bridge if it does not exist yet, at most 15 s). Errors: `STORY_NOT_FOUND`, `NOT_ALLOWED`
    (own status), `START_FAILED` (no chat possible, for instance bridge unreachable). Older phones: for
    MeshUp contacts `startChat {key}`, not offered for statuses from another network (feature `storyChat` in
    `phonecompat.js`, route in `storymedia.js` `chatWay`)
  - Level 26 – info about a group member like “View info” in the app (phone: `desktop/DesktopMemberInfo.kt`):
    `memberInfo {chat, member}` → like `chatInfo` of a one-to-one chat (MeshUp contact or contact in a network) including `chat` =
    the one-to-one chat if it already exists – without creating one. Error `NOT_ALLOWED` (not a member, me, anonymous).
    Without a level, additionally `chat` on `chatInfo` of a one-to-one chat. Older phones: a click on a member, their name at the
    sender or a mention opens the chat including its info via `mentionChat` (feature `memberInfo` in `phonecompat.js`)
  - Level 22 – manage members of a network group as in the app's network info (phone: `desktop/DesktopNetMembers.kt`,
    bridge link 1.14): `chatInfo` names `memberActions` (kick, ban, unban, invite, revoke), `reason`, `banned` and
    `invited`; `netMember {chat, member | identifier, action, reason?}` → `{}` or `{pending: true}` (errors
    `MEMBER_FAILED` with the bridge's message, `NOT_ALLOWED`, `BAD_REQUEST`), `netMemberCandidates {chat}` →
    `{contacts, phone, byId, idHint}`. Without a level, additionally `memberCount` (number of all members of large groups). Older
    phones: no management (feature `netMembers` in `phonecompat.js`)
  - Level 28 – partial updates instead of whole lists (phone: `desktop/DesktopDiff.kt`, computer: `renderer/partial.js`): `chats`
    with `partial: true` (only changed or new chats, `order` = all IDs), `messages` with `partial: true` (changed
    or new messages, `removed` = deleted IDs); the first `chats` of a connection and the response to `open` are
    complete, the phone no longer sends what is unchanged. Without a level, additionally: `open` with `read: false` (do not mark
    as read – the computer opens the chat after connecting or from the background without anyone looking) and
    `media` with `preview` (photo scaled down, longest side in pixels; bubble, album, quote and overview use 640)
  - Level 29 – mentions in captions (phone: `desktop/DesktopMentions.kt`, computer: `renderer/sendview.js`),
    without a new request, only one field: every item in `items` of `sendMedia` takes `mentions` (`[{id, start, length}]` as
    with `send`) in its `caption`; the phone trims the outer whitespace and shifts the ranges along, in groups and
    network groups they go with the photo or file. For this, the send dialog shows the same suggestions after “@” as the
    input field (`mentionsuggest.js`). Older phones skip the field – no suggestions in the caption there
    (feature `captionMentions` in `phonecompat.js`)
  - Level 38 – forwarding with “Recently contacted” as in the app (phone: `ChatTargets.contactedFirst`, computer:
    `renderer/forwardpick.js`), without a new request, only one field: `forwardTargets` with `layout: "contacted"` returns the
    sections `contacted` (up to 8 chats in which you last wrote or called yourself) and `chats` (the rest
    by last activity); contacts without a chat (`contacts`, `network`) only with a search, as sections with `searchOnly:
    true` – without a search they are missing, and `searchHint: true` then says that they exist (notice below the list). “New chat”
    and “Share in chat” (status, `for: "storyShare"`) ask without `layout`. Older phones skip the field – then the
    sections of level 15 (feature `forwardContacted` in `phonecompat.js`)
  - Level 40 – status editor as in the app (phone: `desktop/DesktopStoryOverlays.kt`, computer: `renderer/storyeditor.js`,
    `renderer/storylayers.js`), without a new request, only fields: `storyPost` with a photo or video takes `overlays` =
    layers from back to front `[{kind: "text"|"emoji"|"sticker", text?, sticker?, color, x, y, scale, rotation, size,
    highlight?}]` (center `x`/`y` 0…1 in the finished image, `rotation` degrees clockwise, `size` font size from the slider
    0.5…3, `scale` 0.3…6, `color` signed ARGB like a Kotlin Int, `highlight` = `{kind: "none"|"outline"|"box",
    color?, alpha?, weight?: "thin"|"medium"|"thick"}` – without `color` automatically in contrast, `sticker` = ID from
    `stickers`) and `strokes` = `[{color, width, points: [[x, y], …]}]` (`width` relative to the image width). The phone reads
    leniently (unknown things are dropped, numbers clamped to their limits; at most 40 layers, text up to 700 characters, 200 strokes
    with 2000 points each – the computer simplifies strokes beforehand) and burns them in like its editor: into the photo at its
    resolution (at most 2048 px, on white) or as an overlay into the video in the video's aspect ratio; the trim of
    level 19 stays, stickers that do not exist on the phone (anymore) are dropped. Older phones skip the fields –
    hence the feature `storyEditor` in `phonecompat.js`; the tools only from this level on
  - Level 41 – custom emoji of the networks (Steam emoticons, Discord/Matrix emoji; phone: `desktop/DesktopCustomEmojis.kt`,
    `data/CustomEmojis.kt`, computer: `renderer/customemoji.js`, drawn in `renderer/textformat.js`): messages carry
    `emojis` = `[{start, length, name, id, animated, w, h}]` (ranges in the raw text like `mentions`, where the short name
    “:name:” stands; `id` = SHA-256 of the image, `w`/`h` its dimensions), reactions and `reactors` carry `image` (= `id`, `emoji` is then the
    short name); `{t: "customEmoji", emoji: id}` → `{mime, data}` returns the image (PNG, GIF, WebP or JPEG – on the computer
    remembered on disk by content like stickers, `main/files.js`). The computer shows it as
    `<img class="custom-emoji" alt=":name:" title=":name:">` at line height in the text (formatting, links and mentions
    stay; with differently displayed names the ranges shift along), large like emoji-only and in reactions; if the image is missing,
    the short name is shown again. Older phones send none of this, older computers skip the fields (feature
    `customEmoji` in `phonecompat.js`)
  - Levels 42–55 (currently 55, `DesktopProtocol.API_LEVEL` and `API_LEVEL` in `phonecompat.js`) are described with their feature:
    42 blocking and user search in the network, 43 poll results via the bridge, 46 network communities, 48 sending “View
    once”, 49 write permissions, 50 members of a community, 51 invitations to communities, 52 WhatsApp invitations,
    view once only on the phone and comments – all in [Networks › Computer](../docs/netze.md#computer); 44 chat list in
    M3 style and archive (`archived` on “chats”, “chatSet” with `archived`), 45 custom lists, 53 reordering lists, 54 reordering
    or hiding all filter chips and 55 the network chips as well
    ([multi-device](../docs/mehrgeraete.md#eigene-listen-der-chatliste)), 47 MeshUp communities
    ([MeshUp communities](../docs/communities-meshup.md#computer-stufe-47)), 53 additionally deleting a community, removing from the
    community and pictures of groups not joined ([Deleting](../docs/communities-meshup.md#löschen),
    [Removing members](../docs/communities-meshup.md#mitglieder-entfernen)); also summarized above under “What works”
  - Level 68 – status editor as in the app (phone: `desktop/DesktopStoryTools.kt`): `storyTools` → `{weather: {enabled, places},
    music: {enabled}}` (the phone's switches, recently chosen places without coordinates); `storyWeather` (`action: "search"`, `query`
    → `{places: [{name, details, lat, lon}]}`; `"weather"` with a place or `"here"` for the approximate position of the phone →
    `{weather: {name, kind, celsius, low, high, night, fahrenheit}, places}`); `storyMusic` (`"start"` → `{now, liked}`, `"search"` →
    `{tracks}`, `"cover"` with `track`, `side` → `{mime, data}`, `"load"` with `track`, `seconds` → `{ready, progress}`, then the file
    via `fileInfo`/`fileChunk` with `storyMusic: <track>`); `storyPost` takes `overlay` + `overlaySize` (upload: transparent PNG on top
    of the video), `music` (`{track, startMs, endMs}`) and `linkCard: false`. Errors `WEATHER_OFF`, `MUSIC_OFF`, otherwise
    `TOOL_FAILED` with the phone's text. Why via the phone: switches, places and access are there, the service only sees one address,
    and the page in the browser may not query anything else under its CSP anyway (as with the map, level 24)
  - What the phone sends by itself after connecting (`chats`, `calls`, `liveMap`, `sos`, `netLogins`) is not requested again
    by the computer – only if it fails to arrive within 2.5 s or the interface was loaded in the middle of the session
    (`renderer/sessionpush.js`)
  - Events from the phone: `{t: "event", e: "chats" | "messages" | "profile" | "stories" |
    "progress" | "calls" | "storyUpload", …}` (`calls`: call list like the response to `calls`, the newest 100, on
    connecting and on every change – only to computers from level 16; `storyUpload`: progress of one of your own statuses while
    it is being prepared, `progress` 0…1 or `null` = done, also for statuses from the phone – without a new level); for calls `call` (state or `null`, with `profile`, `screenSharing` and, in a
    group call, `participants[].camera`), `ca`/`cv` (audio or a video fragment from participant
    `k`, separate numbering per sender), `callKeyframe`, `callSlow`, `callVideoDrop`
  Keepalives with `{t: "ping"}`/`{t: "pong"}`, see Connection to the phone.
- mDNS: `_meshup-desktop._tcp` with TXT `k` = first 16 hex characters of SHA-256(key).

## Connection to the phone

Everything is backward compatible in both directions: older peers ignore new fields, and whatever
an older peer does not send is inferred.

- **Keepalive** (`src/shared/link.js`, Liveness; on the phone `LinkLiveness` in
  `DesktopProtocol.kt`): only what arrives counts – on the socket timeout Node also counted its
  own writes, so its own pings used to keep a phone that had fallen silent “connected” forever.
  The computer sends something itself at the latest every 10 s (window in front, call, open request) or 25 s
  and disconnects after 20 s or 45 s without anything from the phone; the phone pings after 25 s of silence and
  disconnects after 60 s. Large transmissions of its own extend the deadline (calculated at 32 KiB/s), because the
  response is queued behind the data. After sleep, when the window is brought up and on requests
  after more than 5 s of silence, the computer probes (response within 6 s). **Silence alone no longer
  disconnects if its own clock was not running:** if the check on the computer comes more than 5 s late (browsers
  throttle the timers of a background tab to one per minute, and they stand still during sleep),
  it probes and only disconnects if nothing came back by the next check – before, a
  background tab dropped out of the connection about every minute while the phone was asleep. After
  60 s of silence the phone likewise probes first (`LinkLiveness.Action.PROBE`, response within 5 s).
- **Fast reconnect** (phone): if the app comes to the foreground, the screen turns on,
  the network changes or a wake-up call arrives, it reconnects immediately or checks the connection
  (response within 4 s); the waiting time then starts at 2 s again, and the mDNS search restarts.
  All known addresses are dialed at the same time (slightly staggered), the handshake only runs
  over the first one that answers.
- **Responsive in standby** (phone, `LinkAwake.kt`): in Doze, timers do not run, and a packet wakes the
  CPU only for a moment. A partial WakeLock (“MeshUp:desktop”) therefore keeps it awake as long as
  the connection has something to do – and only then: until a request has been answered and 3 s after that
  (follow-up requests), 1 s per event to the computer (collect, send), while connecting, in short
  pauses of up to 5 s (reconnecting after a drop, the first failed attempts) and during a
  probe. A connected, unused computer does not keep the phone awake; its ping costs, as
  before, only the time until the pong. Before, responses and new messages in standby often only arrived
  with the next ping (up to 25 s), and one second of waiting turned into minutes.
- **Session end without hanging** (phone): a session is over as soon as the line is closed – any
  of its tasks that fails closes it immediately. The loop waits at most
  2 s for the cleanup, then it reconnects. Before, it waited without a deadline: if a request from the computer got stuck,
  the computer still counted as “connected”, and there was no new attempt until the app was restarted.
- **Knocking at the mesh node** (browser): if the phone is at the node but not connected, the page sends
  its `watch` again (while visible: on return and every minute). The node then reports it to the phone
  once more as reachable, and the phone connects immediately or checks a session it still considers
  open (`RelayTransport.linkAnnounced`) – every report counts, not only the change from “gone” to
  “there”. Older apps ignore the repeated report.
- **Connected in standby** (phone): as long as a computer is connected, the foreground service
  (`MeshService`, type connectedDevice) keeps the app awake – in push mode and without “Reachable in the
  background” too, and likewise after the phone restarts. A foreground service may access the network even in Doze;
  an exemption from battery optimization is not needed. If the computer is gone,
  `LinkKeepAwake` (`LinkPresence.kt`) decides: with push whose current address the computer received on the last
  connect (from level 4) or confirmed during the connection (from level 8), the service keeps running for
  10 minutes after the last sign of life, then
  the app sleeps – if the computer comes back, it wakes it. If it does not know the current address (never connected with
  push, address new since then), the service waits at most 30 minutes, and “Linked devices”
  says that MeshUp must run on the computer once while the app is open – before, the service then ran
  without end, and a computer that was switched off kept the phone permanently under “Active apps”. Without push
  the service keeps searching, otherwise the computer would only find the phone again when the app is opened – for at most
  one day; the attempts become less frequent in the process (at most every minute, from 10 minutes every 5, from
  one hour every 15 minutes). Computers without a sign of life (never seen) and rejected computers do not count.
  Network change, opening the app, wake-up call and a find via mDNS try immediately, “screen on” once.
  Switch “Stay connected in the background” (on) turned off: only as long as a computer is connected, and
  five minutes after that.
- **Honest display** (phone): the subtle notification says “Connected to computer”, during the first
  90 s without a connection “Connecting to “Name” …”, afterwards “Computer “Name” not reachable · last seen 14:52”
  – and nothing about the computer if the service runs for other reasons. “Linked devices” shows
  “Connected”, “Connecting …” or “Not reachable since 14:52”. “Last seen” is the computer's last sign of
  life (stored on connecting, every 5 minutes and on disconnecting).
- **Back on the network without a wake-up call** (phone): if the Wi-Fi changes, the running app tries immediately.
  If it sleeps in push mode, Android freezes it after about one minute; then the
  network-change callback does not arrive (measured in the emulator). That is why the check during sleep (about every
  15 minutes, see `BackgroundWake.kt`) looks for 10 s. If the connection is up, the service starts – from
  the background via an exact alarm (“Alarms & reminders”). Without it Android cuts the
  connection after seconds (background without a service); the computer notices that and wakes the phone via
  push, then the service may start.
- **Wake-up call** (`src/main/wake.js`): with “Push instead of permanent service”, the phone reports its
  push address (`push`) in the hello. If it is not connected, the computer sends a wake-up call like the app does to
  contacts – shortly after startup and after a loss, after sleep, when the window is brought
  up, then at growing intervals (1, 2, 5, 10, 30 min) and at the push of a button (“Wake
  phone”). The phone then starts and connects. By itself, at most six wake-up calls go out per
  loss, after that only if someone is sitting at the computer (at most every 30 min).
  If the address changes during the connection (push turned on or off, new FCM token,
  different ntfy address), a phone from level 8 sends `{t: "push", push}`; the computer stores it
  and confirms with `{t: "pushOk", push}` – only then does the phone rely on it and skip the
  permanent service after a loss. Older computers skip the message.
- **Rejection**: a phone that the computer does not know (anymore) gets, encrypted,
  `{t: "rejected", reason}` – `unknown-phone` (another one is paired), `not-paired` (none at all)
  or `pairing-expired` (code expired). The phone shows that under “Linked devices” with
  “Remove” and only tries every 30 minutes from then on, immediately only after a new QR scan. It recognizes older
  computers without a rejection by three immediate disconnects in a row. The computer subtly shows
  “Another phone (name) is trying to connect” with “Link again”: the QR code
  appears, and the previous phone stays paired until the new one has scanned. If you log the
  computer out on the phone while it is connected, the phone sends `{t: "unlinked"}` – the
  computer then forgets it and shows the QR code again. The same the other way round: if you log the
  phone out on the computer (in the browser: “Log out”), it gets `{t: "unlinked"}` and, from level 9, forgets the computer.
- **Feature level** (`api` in the hello, `src/renderer/phonecompat.js`, `DesktopProtocol.kt`):
  1 reading and writing chats, 2 photos, videos, files, voice messages, polls, editing,
  managing chats, groups, contacts, search, status, 3 calls (`calls`), 4 error codes, rejection,
  wake-up address, keepalive, 5 broadcast lists (`broadcast`), 6 polls with a duration and
  ending them (`poll` with `endsAt`, `pollClose`), 7 request for the live location (`locationRequest`,
  `locationShare`, `locationDecline`, bubbles of kind 8), 8 new push address during the connection
  (`push`, `pushOk`), 9 via the mesh node (QR code with `r=1`, tunnel), `{t: "unlinked"}` also from the computer
  to the phone and `{t: "pushOk", push: null}` if the computer cannot wake an address (for 10 to 15 see
  `phonecompat.js`), 16 media of a chat, call list and own profile (`gallery`, `calls` including the event,
  `profileSet`), 17 new chat with contacts in a network (`startTarget`), 18 creating a status on the computer as in the app
  (video status via `storyPost` with `mime`, `storyPrivacy`, `storyPrivacySet`), 19 trimming videos (`trimStartMs`,
  `trimEndMs`), 20 from the status into the chat (`storyChat`). Without `api`, `calls` counts as level 3, otherwise the computer
  probes once with a search without text (level 2) – “Unknown request” means level 1. If the app
  on the phone is too old for a feature, the notice at the top of the chat list says so (with version
  and a link to the nightly), the buttons are locked, and instead of “Unknown request” it says “MeshUp
  on your phone is too old for this – please update it”.

Only the computer's own key is stored (encrypted via the system's keychain if
possible) and which phone is paired – no chats.

## License notices (NOTICE)

The Roboto font in `src/renderer/fonts/` (variable, Latin including extensions, from the npm package
`@fontsource-variable/roboto` 5.3.0) is licensed under the SIL Open Font License 1.1 – Copyright 2011 The Roboto Project Authors
(https://github.com/googlefonts/roboto-classic); the full license text is next to it in `LICENSE-Roboto.txt` and
is shipped with MeshUp in the browser under `fonts/`.

The fonts of the status editor (`story-*.woff2`, Noto Serif and Dancing Script from the npm packages `@fontsource-variable/noto-serif`
and `@fontsource-variable/dancing-script` 6.0.1) are licensed under the SIL Open Font License 1.1 as well; authors and license text in
`LICENSE-Status-Schriften.txt` next to them.

The emoji data in `src/renderer/emojidata.js` (and thus in the `app.js` of MeshUp in the browser) comes from
emojibase-data; its names and keywords from the Unicode CLDR. Both notices are also in the header of the file.

emojibase-data (https://emojibase.dev):

```
MIT License

Copyright (c) 2017-2019 Miles Johnson

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

Unicode CLDR (https://cldr.unicode.org): Unicode License v3 (SPDX `Unicode-3.0`), Copyright © 1991-2025
Unicode, Inc. – the full text is in the header of `src/renderer/emojidata.js`.

For the stickers (only loaded on demand, see [Stickers](#stickers)):

- **ONNX Runtime Web** 1.30.0 (https://github.com/microsoft/onnxruntime, npm `onnxruntime-web`): MIT License,
  Copyright (c) Microsoft Corporation. The WebAssembly file contains further parts under their own licenses (among others ONNX,
  Protocol Buffers, Eigen, Abseil, FlatBuffers – https://github.com/microsoft/onnxruntime/blob/main/ThirdPartyNotices.txt).
  Text in `src/renderer/vendor/ort/LICENSE.txt` (created by `tools/vendor.js`, in the browser under `vendor/ort/`).
- **lottie-web** 5.13.0 (https://github.com/airbnb/lottie-web, `lottie_light`): MIT License, Copyright (c) 2015 Bodymovin –
  text in `src/renderer/vendor/LICENSE-lottie-web.md`.
- **U²-Netp** (U²-Net, Xuebin Qin et al., https://github.com/xuebinqin/U-2-Net): Apache License 2.0 – converted
  to ONNX, weights FP16 (`src/renderer/models/u2netp_320_fp16w.onnx`).
- **MagicTouch** (MediaPipe, Google LLC, model card https://storage.googleapis.com/mediapipe-assets/Model%20Card%20MagicTouch.pdf):
  Apache License 2.0 – converted from TensorFlow Lite to ONNX, weights FP16 (`src/renderer/models/magic_touch_512.onnx`).
  Notes on both models in `src/renderer/models/NOTICE.txt`, the license text next to it in `LICENSE-Apache-2.0.txt`
  (both also in the browser under `models/`).
