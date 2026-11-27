# dodosmp plugin

## Setup

For setup instructions, please see the [Fabric Documentation page](https://docs.fabricmc.net/develop/getting-started/creating-a-project#setting-up) related to the IDE that you are using.

## Rules and join message

Admins (op level 2+) can configure the messages sent privately to each player on every join:

```text
/dodosmpplugin settings add rule "Be respectful"
/dodosmpplugin settings add rule "No griefing"
/dodosmpplugin settings remove rule 1
/dodosmpplugin settings set join_message "Welcome to DodoSMP!"
/dodosmpplugin settings list
```

Rules start at 1. Removing a rule renumbers the remaining rules. Players see
`This server has these rules:` followed by the numbered list, only when rules exist.
Empty rules are rejected. Set `join_message` to `""` to clear the join message.

Changes are saved to `config/dodosmp.json` and apply on the next join without a reload
or restart. Existing configs remain compatible. Rules are stored in the `rules` array
and the join message in the `join_message` string alongside the existing `features`
and boolean `settings` maps.

Both features can also be toggled immediately using `/dodosmpplugin enable rules`,
`/dodosmpplugin disable rules`, `/dodosmpplugin enable join_message`, or
`/dodosmpplugin disable join_message`.

## Scythe

All hoes gain the spear's maximum melee reach (4.5 blocks in survival, 6.5 in
creative), while retaining the ability to hit nearby targets and till soil.
Successful player melee hits pull living targets toward the attacker. Both the
normal hit and the sprint/Knockback bonus keep vanilla strength and knockback
resistance. When the attacker is above the target, the pull is directed upward
toward the attacker as well, including while the target is airborne. Higher
Knockback levels strengthen this upward pull. Vanilla ground lift is retained
as a minimum; level or lower attackers keep the usual reversed horizontal hit.
Knockback can be applied to hoes using an enchanted book at an anvil or through
enchanting. Other tools and projectile hits keep their normal behavior.

Use `/dodosmpplugin disable scythe` or `/dodosmpplugin enable scythe` to toggle
the feature. Held/inventory hoes update on the next server tick; stored hoes
update when brought back into a player's inventory. Disabling restores each
hoe's original range, including custom ranges, across server restarts.

## License

This template is available under the CC0 license. Feel free to learn from it and incorporate it in your own projects.
