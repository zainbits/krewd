"""Projects: one list of names for the chats on Home and the cards of the task board.

- A name that is already there, whatever its capitals or spaces, is that project (`projects.key`, made by the database).
- A card and its chat always have the same project. `_give_project` is the only thing that changes one: it writes the
  card, its chat and what the board's history says of it in one transaction, whichever side the change came from.
- What the owner picks by hand stays (`board_cards.project_locked`, also when they picked none): the board's manager
  only fills in the others.
- Deleting keeps the chats and cards, which then have no project. The row stays a day, hidden, so Undo brings the
  project back with everything still in it.
- Side sessions start in their parent's project; routine runs and the board manager's own chat never have one.

Clients get the whole list (`projects` in the snapshot, and as an event when it changes) and a chat's `project_id`, so
a rename or a delete is one event. Cards carry the name too, for apps before 0.68.

The Hub mixes this class in, so `self` here is the hub.
"""

from __future__ import annotations

import uuid
from typing import Any

import asyncpg

from .routines import Invalid

NAME_MAX = 60
KEEP_DELETED = "1 day"  # how long Undo could bring a deleted project back

# The key of the name in $1, as the table makes it.
KEY = r"lower(regexp_replace($1, '\s+', '', 'g'))"


def squash(text: str) -> str:
    """A name without anything but letters and digits: how the manager's words are matched to a known project."""
    return "".join(ch for ch in text.casefold() if ch.isalnum())


def clean_name(name: str | None) -> str:
    """One line, trimmed; "" when nothing is left."""
    name = " ".join((name or "").split())
    if len(name) > NAME_MAX:
        raise Invalid(f"a project's name has at most {NAME_MAX} characters")
    return name


class ProjectsMixin:
    """Project methods of the Hub (see the module's docstring)."""

    def _projects_init(self) -> None:
        self.projects_sent: list[dict[str, str]] | None = None  # the last `projects` event, to skip repeats

    async def list_projects(self) -> list[dict[str, str]]:
        """Every project, the one given last first."""
        return [{"id": str(r["id"]), "name": r["name"]} for r in await self.pool.fetch(
            "select id, name from projects where deleted_at is null order by used_at desc, name")]

    async def projects_changed(self) -> None:
        """Send the list, unless it is the same as the last one sent. Only the newest event is kept."""
        projects = await self.list_projects()
        if projects == self.projects_sent:
            return
        self.projects_sent = projects
        seq = await self.emit(None, "projects", {"projects": projects})
        await self.pool.execute("delete from events where session_id is null and kind = 'projects' and seq < $1", seq)
        await self.board_changed()  # it lists the names, for apps before 0.68

    async def _project_row(self, project_id: uuid.UUID, deleted: bool = False) -> Any:
        from .hub import NotFound

        row = await self.pool.fetchrow(
            f"select * from projects where id = $1 and deleted_at is {'not ' if deleted else ''}null", project_id)
        if row is None:
            raise NotFound("project not found")
        return row

    async def _project_named(self, name: str) -> uuid.UUID:
        """The project of that name, made when there is none."""
        name = clean_name(name)
        if not name:
            raise Invalid("a project needs a name")
        return await self.pool.fetchval(
            """insert into projects (name) values ($1)
               on conflict (key) where deleted_at is null do update set used_at = now() returning id""", name)

    async def _project_meant(self, name: str) -> uuid.UUID:
        """The project an agent means by a name: a known one when only its spelling differs (a dash, a dot), else as
        `_project_named`."""
        name = clean_name(name)
        projects = await self.list_projects()
        exact = await self.pool.fetchval(f"select id from projects where key = {KEY} and deleted_at is null", name)
        close = next((p["id"] for p in projects if squash(name) and squash(p["name"]) == squash(name)), None)
        return exact or (uuid.UUID(close) if close else await self._project_named(name))

    async def _give_project(self, project_id: uuid.UUID | None, *, session_id: uuid.UUID | None = None,
                            card_id: uuid.UUID | None = None, by_owner: bool = False) -> bool:
        """Put a chat (with its card) or a card (with its chat) in a project, or in none. Not `by_owner`: only when the
        owner has not picked one by hand. False: they had, so nothing changed."""
        async with self.pool.acquire() as conn, conn.transaction():
            # The card first, whichever side it came from, so two changes at once wait for each other.
            card = await conn.fetchrow(
                f"""update board_cards set project_id = $2, project_locked = project_locked or $3, updated_at = now()
                    where {'id' if card_id else 'session_id'} = $1 and ($3 or not project_locked)
                    returning id, session_id""", card_id or session_id, project_id, by_owner)
            if card is None and (card_id or await conn.fetchval(
                    "select 1 from board_cards where session_id = $1", session_id)):
                return False
            chat = card["session_id"] if card else session_id
            if chat:
                await conn.execute("update sessions set project_id = $2 where id = $1", chat, project_id)
            if card:
                await conn.execute("update board_history set project_id = $2 where card_id = $1", card["id"], project_id)
            elif session_id:  # the chat of a finished card that has left the board has its card's id
                await conn.execute("update board_history set project_id = $2 where card_id = $1", session_id, project_id)
            if project_id:
                await conn.execute("update projects set used_at = now() where id = $1", project_id)
        await self.projects_changed()  # before the chat and the card: they name it by its id
        if chat:
            await self.emit_session(chat)
        if card:
            await self.card_changed(card["id"])
        return True

    async def set_chat_project(self, session_id: uuid.UUID, project_id: uuid.UUID | None = None,
                               name: str | None = None) -> None:
        """The owner puts a chat in a project (by its id, or by a name, new or known), or takes it out."""
        from .hub import Conflict

        session = await self.get_session(session_id)
        if session["run_chat"]:
            raise Conflict("A routine's run has no project: its next run may delete it")
        if session["manager"]:
            raise Conflict("The board manager's own chat has no project")
        if name is not None:
            project_id = await self._project_named(name)
        elif project_id:
            await self._project_row(project_id)
        await self._give_project(project_id, session_id=session_id, by_owner=True)

    async def rename_project(self, project_id: uuid.UUID, name: str) -> dict[str, str]:
        from .hub import Conflict

        name = clean_name(name)
        if not name:
            raise Invalid("a project needs a name")
        await self._project_row(project_id)
        try:
            await self.pool.execute("update projects set name = $2 where id = $1", project_id, name)
        except asyncpg.UniqueViolationError:
            raise Conflict(f"{name} is already a project") from None
        await self._project_changed(project_id)
        return {"id": str(project_id), "name": name}

    async def delete_project(self, project_id: uuid.UUID, unused: bool = False) -> bool:
        """The project goes; its chats and cards stay, without one. `unused`: only when nothing is in it (undoing the
        change that made it). Returns whether it went."""
        await self._project_row(project_id)
        gone = await self.pool.fetchval(
            """update projects set deleted_at = now() where id = $1 and deleted_at is null and (not $2 or not (
                   exists (select 1 from sessions where project_id = $1) or exists (select 1 from board_cards where project_id = $1)
                   or exists (select 1 from board_history where project_id = $1))) returning 1""", project_id, unused)
        if gone:
            await self._project_changed(project_id)
        return bool(gone)

    async def restore_project(self, project_id: uuid.UUID) -> dict[str, str]:
        """Undo a delete: everything that was in it and has no other project since is in it again. When a new project
        has taken its name meanwhile, that one gets them."""
        row = await self._project_row(project_id, deleted=True)
        async with self.pool.acquire() as conn, conn.transaction():
            now = await conn.fetchrow("select id, name from projects where key = $1 and deleted_at is null", row["key"])
            if now is None:
                await conn.execute("update projects set deleted_at = null where id = $1", project_id)
            else:
                for table in ("board_cards", "sessions", "board_history"):
                    await conn.execute(f"update {table} set project_id = $2 where project_id = $1", project_id, now["id"])
        project = now or row
        await self._project_changed(project["id"], chats=now is not None)
        return {"id": str(project["id"]), "name": project["name"]}

    async def _project_changed(self, project_id: uuid.UUID, chats: bool = False) -> None:
        """After its name or whether it is there changed: the list and its cards, which show the name. Its chats name it
        by id, so they only change (`chats`) when they moved to another one."""
        await self.projects_changed()
        for r in await self.pool.fetch("select id from board_cards where project_id = $1", project_id):
            await self.card_changed(r["id"])
        if chats:
            for r in await self.pool.fetch("select id from sessions where project_id = $1", project_id):
                await self.emit_session(r["id"])

    async def _projects_clean(self) -> None:
        await self.pool.execute(f"delete from projects where deleted_at < now() - interval '{KEEP_DELETED}'")
