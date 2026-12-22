package com.hirshi001.quicgdx.client;

import com.hirshi001.quicgdx.SendBudget;
import com.hirshi001.quicgdx.engine.EngineSendBudget;

/** Shows the engine's budget to a scheduler written against the core API. One is reused for every call. */
public final class SendBudgetAdapter implements SendBudget {
	public EngineSendBudget budget;

	@Override
	public int remaining () {
		return budget.remaining();
	}

	@Override
	public void limit (int maxBytes) {
		budget.limit(maxBytes);
	}

	@Override
	public void hold () {
		budget.hold();
	}
}
