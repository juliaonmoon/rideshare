-- 085: "Your rider is at the pickup spot" / "is sharing their location" clear themselves once the rider is picked up
-- or the ride ends, so an old alert can never pop up again. Run once in the Supabase SQL editor (safe to run again).
create or replace function public._clear_rider_alerts() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  if new.status <> 'accepted' or new.picked_up_at is not null then
    update public.notices set read_at = now() where match_id = new.id and kind in ('rider_here', 'rider_sharing') and read_at is null;
  end if;
  return new;
end $$;
drop trigger if exists matches_clear_rider_alerts on public.matches;
create trigger matches_clear_rider_alerts after update of status, picked_up_at on public.matches for each row execute function public._clear_rider_alerts();

update public.notices n set read_at = now()
  from public.matches m
  where m.id = n.match_id and n.kind in ('rider_here', 'rider_sharing') and n.read_at is null
    and (m.status <> 'accepted' or m.picked_up_at is not null);
