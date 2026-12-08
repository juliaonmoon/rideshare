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

-- No trip, no alert: the phone is only told about rides on a trip that is still on.
create or replace function public.driver_notice_alerts_token(p_token text)
returns jsonb language plpgsql security definer set search_path = public as $$
declare u uuid; j jsonb;
begin
  select driver_id into u from public.tracking_tokens
    where token_hash = encode(sha256(convert_to(coalesce(p_token, ''), 'UTF8')), 'hex') and expires_at > now();
  if u is null then raise exception 'Invalid or expired token'; end if;
  select coalesce(jsonb_agg(jsonb_build_object('id', n.id, 'kind', n.kind, 'title', n.title, 'body', n.body) order by n.created_at), '[]'::jsonb) into j
    from public.notices n
    join public.matches m on m.id = n.match_id
    join public.trips t on t.id = m.trip_id and t.active
    where n.user_id = u and n.kind in ('ride_cancelled_by_rider', 'rider_here', 'rider_sharing') and n.read_at is null and n.created_at > now() - interval '3 hours';
  return j;
end $$;
revoke all on function public.driver_notice_alerts_token(text) from public;
grant execute on function public.driver_notice_alerts_token(text) to anon, authenticated;
