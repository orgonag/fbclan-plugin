package com.github.orgonag.fbclan.ui;

import com.github.orgonag.fbclan.FinalBossConfig;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.lfg.Activity;
import com.github.orgonag.fbclan.lfg.FormedParty;
import com.github.orgonag.fbclan.lfg.Killcounts;
import com.github.orgonag.fbclan.lfg.Party.Applicant;
import com.github.orgonag.fbclan.lfg.Party;
import com.github.orgonag.fbclan.lfg.PartyApi;
import com.github.orgonag.fbclan.lfg.PartyBoard;
import java.awt.Color;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Function;
import java.util.function.Consumer;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import net.runelite.client.game.ItemManager;

/**
 * The LFG tab: host a party (via {@link HostWizard}), browse and apply,
 * manage applicants, and see recently formed parties. Renders whatever
 * PartyBoard holds; every write goes through the board (executor) and
 * re-renders on the EDT.
 */
@Singleton
public class PartiesTab extends Tab
{
    private static final Color OFFLINE = new Color(0xBF3F3F);
    private static final long ERROR_SHOWN_MS = 30_000;

    private final Clan clan;
    private final FinalBossConfig config;
    private final PartyBoard board;
    private final PartyApi api;
    private final Killcounts killcounts;
    private final ItemManager items;
    private final Btn hostButton;
    private HostWizard wizard;
    private String actionError;
    private long actionErrorAt;
    private Object filter;
    // Off by default: full parties stay visible (a full scheduled one until it starts).
    private boolean hideFull = false;
    private boolean showFormed = true;
    // The list missed a redraw while the tab was hidden.
    private boolean stale = true;
    private final ApplyForm applyForm;
    private final AddMemberForm addMember;
    private final FormedCard formedCard;

    @Inject
    public PartiesTab(Clan clan, FinalBossConfig config, PartyBoard board, PartyApi api, Killcounts killcounts,
                      ItemManager items, @Named("finalboss") ScheduledExecutorService executor)
    {
        super("Looking for Group", executor);
        this.clan = clan;
        this.config = config;
        this.board = board;
        this.api = api;
        this.killcounts = killcounts;
        this.items = items;
        applyForm = new ApplyForm(clan, config, killcounts, board, api, this::render, this::setActionError);
        addMember = new AddMemberForm(board, api, this::setActionError);
        formedCard = new FormedCard(items, board, api, this::run);

        hostButton = Theme.button("Host a party", Btn.Kind.PRIMARY, () -> openWizard(null));
        control(hostButton);
        List<Object> filters = new ArrayList<>();
        filters.add("All activities");
        Collections.addAll(filters, Activity.Category.values());
        Collections.addAll(filters, Activity.values());
        JComboBox<Object> filterBox = LfgUi.combo(filters.toArray());
        filterBox.addActionListener(e -> {
            Object sel = filterBox.getSelectedItem();
            filter = sel instanceof String ? null : sel;
            render();
        });
        control(filterBox);
        Btn formedChip = toggle("Formed", showFormed, on -> showFormed = on);
        formedChip.setToolTipText("Parties that filled up: ASAP ones for 3 hours, scheduled ones until 12 hours after their start");
        control(LfgUi.pair(toggle("Hide full", hideFull, on -> hideFull = on), formedChip));

        board.setListener(() -> SwingUtilities.invokeLater(this::render));
        render();
    }

    @Override
    public void refresh()
    {
        // Reopening the tab clears the last action's leftover error.
        actionError = null;
        if (stale) render();
        executor.submit(board::refresh);
    }

    // Logout / config change / shutdown: drop transient UI state. The
    // wizard is left alone here (a settings change must not eat a
    // half-filled form); closeWizard() handles logout and shutdown.
    public void reset()
    {
        applyForm.reset();
        addMember.reset();
        actionError = null;
        render();
    }

    public void closeWizard()
    {
        if (wizard != null) wizard.close();
    }

    // ------------------------------------------------------------ host wizard

    // `target` = the post to edit, or null to host a new one.
    private void openWizard(Party target)
    {
        Session session = clan.snapshot();
        if (!clan.current(session)) return;
        String id = target == null ? null : target.getId();
        if (wizard != null && wizard.isOpen())
        {
            if (wizard.follow(target))
            {
                wizard.focus();
                return;
            }
            // A window open for something else would save the wrong thing; start over for this one.
            wizard.close();
        }
        Party initial = target == null ? api.lastSetup(session) : target;
        wizard = new HostWizard(SwingUtilities.getWindowAncestor(this), killcounts, initial, limits(board.mine(), id),
            p -> partyCard(p, false), w -> {
                if (clan.current(session)) submit(w);
                else w.close();
            });
        wizard.setBusy(board.isBusy());
        wizard.setWorld(board.world());
    }

    // Which start-time choices are open, not counting the post being edited.
    static WhenPicker.Limits limits(List<Party> mine, String editingId)
    {
        boolean asapTaken = false;
        int scheduled = 0;
        for (Party p : mine)
        {
            if (p.getId().equals(editingId)) continue;
            if (p.isScheduled()) scheduled++;
            else asapTaken = true;
        }
        return new WhenPicker.Limits(asapTaken, scheduled >= Party.MAX_SCHEDULED);
    }

    private boolean stillListed(Party post)
    {
        return board.parties().stream().anyMatch(p -> p.getId().equals(post.getId()) && p.getVersion() == post.getVersion());
    }

    // From the wizard's Post/Save. Result: null closes it, else the error shows in it.
    private void submit(HostWizard w)
    {
        String rsn = clan.rsn();
        if (rsn == null)
        {
            w.showError("Log in to host a party.");
            return;
        }
        try
        {
            if (w.isEdit() && board.mine().stream().noneMatch(w::follow))
            {
                w.showError("This post changed or closed. Check the board and reopen it before editing.");
                return;
            }
            Party party = w.build(rsn, board.world());
            board.run(s -> api.save(s, party), "Couldn't save your party. Check the board and try again.", message -> SwingUtilities.invokeLater(() -> {
                if (message == null) w.close();
                else w.showError(message);
                render();
            }));
        }
        catch (IllegalArgumentException e)
        {
            w.showError(e.getMessage());
        }
    }

    // ------------------------------------------------------------ render

    private void render()
    {
        String rsn = clan.rsn();
        List<Party> mine = board.mine();
        Set<String> mineIds = new HashSet<>();
        mine.forEach(p -> mineIds.add(p.getId()));
        addMember.keep(mineIds);
        if (System.currentTimeMillis() - actionErrorAt > ERROR_SHOWN_MS) actionError = null;
        showError(actionError != null ? actionError : board.refreshError());
        note.setText(board.online().isEmpty() ? "" : board.online().size() + " in clan chat");
        // Host stays available until both the ASAP slot and all scheduled slots are used.
        WhenPicker.Limits slots = limits(mine, null);
        boolean full = slots.asapTaken && slots.laterFull;
        hostButton.setEnabled(!board.isBusy() && clan.isVerified() && config.enableLfg() && !full);
        hostButton.setToolTipText(full ? "Post limit reached (1 ASAP + " + Party.MAX_SCHEDULED + " scheduled)" : null);
        if (wizard != null && wizard.isOpen())
        {
            wizard.setBusy(board.isBusy());
            wizard.setWorld(board.world());
            // A member accepted meanwhile locks the size and roles in the open window.
            mine.forEach(wizard::follow);
        }
        // Hidden (another tab, or the panel closed): the board still polls
        // for notifications, but the list and its kill-count lookups wait
        // until the tab is shown again.
        stale = !isShowing();
        board.watch(!stale);
        if (stale) return;

        List<Party> others = new ArrayList<>();
        for (Party p : board.parties())
        {
            boolean hidden = hideFull && p.isFull() && p.applicantFor(rsn) == null;
            if (!p.isHostedBy(rsn) && passes(p.getActivity()) && !hidden) others.add(p);
        }
        // Parties the player is in (or waiting on) float to the top; then ASAP, then soonest.
        others.sort((a, b) -> {
            boolean ia = a.applicantFor(rsn) != null;
            boolean ib = b.applicantFor(rsn) != null;
            return ia != ib ? (ia ? -1 : 1) : PartyBoard.ORDER.compare(a, b);
        });
        fill(() -> {
            if (!mine.isEmpty())
            {
                list.add(Theme.caps("Your posts (" + mine.size() + ")"));
                mine.forEach(p -> list.add(hostCard(p)));
                list.add(Theme.caps("Open parties (" + others.size() + ")"));
            }
            if (others.isEmpty())
            {
                list.add(Theme.centered(!config.enableLfg() ? "LFG is switched off in the plugin settings."
                    : !board.loaded() ? "Not loaded yet." : board.parties().isEmpty() ? "No parties are being hosted right now."
                    : board.parties().size() == mine.size() ? "No other parties right now." : "No parties match your filters."));
            }
            for (Party p : others)
            {
                list.add(partyCard(p, true));
            }
            if (showFormed && board.loaded())
            {
                List<FormedParty> formed = new ArrayList<>();
                for (FormedParty f : board.formed())
                {
                    if (passes(f.getActivity())) formed.add(f);
                }
                list.add(Theme.caps("Formed parties (" + formed.size() + ")"));
                if (formed.isEmpty())
                {
                    list.add(Theme.centered(board.formed().isEmpty() ? "No parties have formed recently." : "No formed parties match your filter."));
                }
                for (FormedParty f : formed)
                {
                    list.add(formedCard.view(f, clan.rsn(), Instant.ofEpochMilli(clan.now())));
                }
            }
        });
    }

    private boolean passes(Activity a)
    {
        return filter == null || filter == a || filter == a.getCategory();
    }

    // ------------------------------------------------------------ cards

    // Board card, or (interactive = false) the wizard's preview of a draft.
    JComponent partyCard(Party p, boolean interactive)
    {
        String rsn = clan.rsn();
        Card card = Theme.card(null);
        boolean hostOnline = !interactive || board.online().contains(Names.player(p.getHostRsn()));
        String asap = p.isScheduled() ? "" : " · ASAP";
        JComponent host = Theme.wrap(p.getHostRsn() + asap + " · " + Theme.timeAgo(p.getCreatedAt()), hostOnline ? Theme.GREEN : OFFLINE);
        card.add(LfgUi.head(items, p.getActivity(), p.title(), host, p.memberCount() + "/" + p.getCapacity()));
        JLabel start = LfgUi.start(p);
        if (start != null) card.add(start);
        card.add(Theme.seats(p.memberCount(), p.getCapacity()));
        meta(card, p, interactive);
        body(card, p);
        List<Applicant> accepted = p.accepted();
        if (!accepted.isEmpty())
        {
            List<String> names = new ArrayList<>();
            accepted.forEach(a -> names.add(a.label()));
            card.add(Theme.wrap("With: " + String.join(", ", names), Theme.SUB));
        }
        if (!interactive) return card;

        Applicant mine = p.applicantFor(rsn);
        if (mine != null)
        {
            String state = mine.isAccepted() ? "Accepted" : mine.isPending() ? "Pending" : "Declined";
            Btn leave = LfgUi.send(board, mine.isAccepted() ? "Leave party" : mine.isPending() ? "Withdraw" : "Dismiss", Btn.Kind.GHOST,
                () -> run(s -> board.leave(s, p.getId()), "Couldn't withdraw — try again."));
            card.add(Theme.row(null, Theme.bold(state, mine.isAccepted() ? Theme.GREEN : Theme.SUB), leave));
        }
        else
        {
            card.add(applyForm.view(p));
        }
        return card;
    }

    private JPanel hostCard(Party p)
    {
        Card card = Theme.card(Theme.ACCENT);
        JLabel asap = p.isScheduled() ? null : Theme.text("ASAP · " + Theme.timeAgo(p.getCreatedAt()), Theme.SUB);
        card.add(LfgUi.head(items, p.getActivity(), p.title(), asap, p.memberCount() + "/" + p.getCapacity()));
        JLabel start = LfgUi.start(p);
        if (start != null) card.add(start);
        card.add(Theme.seats(p.memberCount(), p.getCapacity()));
        meta(card, p, true);
        body(card, p);
        List<Applicant> pending = p.pending();
        List<Applicant> accepted = p.accepted();
        if (!pending.isEmpty())
        {
            card.add(Theme.bold("Applicants (" + pending.size() + ")", Theme.ACCENT_HI));
            pending.forEach(a -> card.add(applicantRow(p, a, true)));
        }
        if (!accepted.isEmpty())
        {
            card.add(Theme.bold("Members", Theme.ACCENT_HI));
            accepted.forEach(a -> card.add(applicantRow(p, a, false)));
        }
        if (pending.isEmpty() && accepted.isEmpty()) card.add(Theme.text("No applicants yet.", Theme.SUB));
        if (!p.isFull()) card.add(addMember.view(p));
        Btn edit = Theme.button("Edit", Btn.Kind.GHOST, () -> openWizard(p));
        edit.setEnabled(!board.isBusy() && clan.isVerified() && config.enableLfg());
        card.add(LfgUi.pair(edit,
            LfgUi.send(board, "Cancel post", Btn.Kind.DANGER, () -> cancel(p))));
        return card;
    }

    static String cancelPrompt(Party post)
    {
        int players = post.pending().size() + post.memberCount() - 1;
        // A player may have joined since the last poll, even on an empty card.
        String prompt = "Cancel your " + post.title() + " party (" + PartyBoard.when(post.getScheduledFor()) + ")?";
        return players == 0 ? prompt : prompt + "\n" + players
            + (players == 1 ? " other player is" : " other players are") + " signed up or waiting.";
    }

    private void cancel(Party post)
    {
        Session session = clan.snapshot();
        if (!clan.current(session) || !post.isHostedBy(session.getRsn())) return;
        if (!LfgUi.confirm(this, cancelPrompt(post), "Keep party", "Cancel party") || !clan.current(session)) return;
        run(s -> s == session && stillListed(post) ? api.disband(s, post.getId())
            : "This party changed. Check the board before cancelling.", "Couldn't cancel — try again.");
    }

    // Loot rule, min KC, learner/teacher.
    private static void meta(JPanel card, Party p, boolean showWorld)
    {
        if (showWorld) LfgUi.world(card, p.getWorld());
        List<String> meta = new ArrayList<>();
        meta.add("Loot: " + p.getLootRule().getDisplayName());
        if (p.getMinKc() > 0) meta.add(p.getMinKc() + "+ KC");
        if (p.isLearner()) meta.add("Learner");
        if (p.isTeacher()) meta.add("Teacher");
        card.add(Theme.text(String.join(" · ", meta), Theme.SOFT));
    }

    // Needs line and quoted description.
    private void body(JPanel card, Party p)
    {
        if (p.getActivity().hasRoles())
        {
            String needs = p.isFull() ? "" : p.needs();
            card.add(Theme.wrap(p.isFull() ? "Full" : needs.isEmpty() ? "Roles: any" : "Needs: " + needs, Theme.SUB));
        }
        else if (p.isFull())
        {
            card.add(Theme.text("Full", Theme.SUB));
        }
        if (p.getDescription() != null && !p.getDescription().trim().isEmpty()) card.add(Theme.wrap("\"" + p.getDescription() + "\"", Theme.SUB));
    }

    private JPanel applicantRow(Party p, Applicant a, boolean pending)
    {
        boolean online = board.online().contains(Names.player(a.getRsn()));
        List<String> detail = new ArrayList<>();
        if (a.getRole() != null) detail.add(a.getRole().getDisplayName());
        if (a.isLearner()) detail.add("learner");
        if (!a.isAddedByHost())
        {
            String kc = applicantKc(p, a);
            if (kc != null) detail.add(kc);
        }
        JPanel who = Theme.stack(0);
        who.add(Theme.text(a.label(), online ? Theme.GREEN : OFFLINE));
        if (!detail.isEmpty()) who.add(Theme.wrap(String.join(" · ", detail), Theme.SUB));
        JPanel buttons = Theme.stack(2);
        if (pending)
        {
            Btn accept = LfgUi.small(LfgUi.send(board, "Accept", Btn.Kind.PRIMARY,
                () -> run(s -> api.setStatus(s, p.getId(), a.getRsn(), Party.Status.ACCEPTED), "Couldn't accept — try again.")));
            if (p.isFull())
            {
                accept.setEnabled(false);
                accept.setToolTipText("Party is full");
            }
            buttons.add(accept);
            buttons.add(LfgUi.small(LfgUi.send(board, "Decline", Btn.Kind.GHOST,
                () -> run(s -> api.setStatus(s, p.getId(), a.getRsn(), Party.Status.DECLINED), "Couldn't decline — try again."))));
        }
        else
        {
            buttons.add(LfgUi.small(LfgUi.send(board, "Kick", Btn.Kind.DANGER, () -> {
                if (LfgUi.confirm(this, "Kick " + a.label() + " from your " + p.title() + " party?", "Keep", "Kick"))
                    run(s -> board.kick(s, p.getId(), a.getRsn()), "Couldn't kick — try again.");
            })));
        }
        return Theme.row(null, who, buttons);
    }

    // What a host sees next to an applicant, in order of trust: the KC
    // their own client recorded, else a hiscore lookup, else what they
    // typed "(self)", else unknown. Null when the activity has no KC.
    private String applicantKc(Party p, Applicant a)
    {
        if (!p.getActivity().hasKillcount()) return null;
        if (a.getKc() != null && a.getKcSource() == Party.KcSource.LOCAL) return "KC " + a.getKc();
        boolean pending = false;
        if (config.lfgKcLookups())
        {
            Killcounts.Hiscore h = killcounts.cached(a.getRsn(), p.getActivity());
            if (h == null)
            {
                killcounts.lookup(a.getRsn(), p.getActivity(), () -> SwingUtilities.invokeLater(this::render));
                pending = true;
            }
            else if (h.known(p.isHard()))
            {
                return "KC " + h.kc(p.isHard()) + " (hiscores)";
            }
        }
        if (a.getKc() != null) return "KC " + a.getKc() + " (self)";
        return pending ? "KC ..." : "KC ?";
    }

    // ------------------------------------------------------------ helpers

    private void run(Function<Session, String> action, String failure)
    {
        board.run(action, failure, message -> SwingUtilities.invokeLater(() -> setActionError(message)));
    }

    // An on/off chip that re-renders the list when flipped.
    private Btn toggle(String label, boolean initial, Consumer<Boolean> onChange)
    {
        boolean[] on = {initial};
        Btn[] chip = new Btn[1];
        chip[0] = Theme.button(label, Btn.Kind.CHIP, () -> {
            on[0] = !on[0];
            chip[0].setOn(on[0]);
            onChange.accept(on[0]);
            render();
        });
        chip[0].setOn(initial);
        return chip[0];
    }

    // EDT. The last action's failure wins over the board's refresh error
    // for a short while; null clears it.
    private void setActionError(String message)
    {
        actionError = message;
        actionErrorAt = System.currentTimeMillis();
        render();
    }
}
