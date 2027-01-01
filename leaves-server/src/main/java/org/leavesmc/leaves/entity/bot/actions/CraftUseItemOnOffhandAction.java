package org.leavesmc.leaves.entity.bot.actions;

import org.leavesmc.leaves.bot.agent.actions.*;
import org.leavesmc.leaves.entity.bot.action.*;

public class CraftUseItemOnOffhandAction extends CraftTimerBotAction<UseItemOnOffhandAction, ServerUseItemOnOffhandAction> implements UseItemOnOffhandAction {

    public CraftUseItemOnOffhandAction(ServerUseItemOnOffhandAction serverAction) {
        super(serverAction, CraftUseItemOnOffhandAction::new);
    }

    @Override
    public int getUseTickTimeout() {
        return serverAction.getUseTick();
    }

    @Override
    public CraftUseItemOnOffhandAction setUseTickTimeout(int useTick) {
        serverAction.setUseTick(useTick);
        return this;
    }
}
