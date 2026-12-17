import { test } from "node:test";
import assert from "node:assert/strict";
import { _setFirestoreDriverForTesting } from "../src/firestore.js";
import { hasActivePremiumEntitlement } from "../src/premiumEntitlement.js";

const NOW = 1_800_000_000_000;

async function checkEntitlement(profile, privateData) {
  _setFirestoreDriverForTesting({
    async getDocument(path) {
      if (path === "users/test-user/private/details" && privateData !== undefined) {
        return { name: path, data: privateData };
      }
      return null;
    },
  });

  try {
    return await hasActivePremiumEntitlement(
      {},
      "test-user",
      profile,
      null,
      NOW
    );
  } finally {
    _setFirestoreDriverForTesting(null);
  }
}

test("Premium entitlement requires a valid future expiry", async () => {
  assert.equal(
    await checkEntitlement(
      { isPremium: true },
      { premiumExpiryDate: NOW + 86_400_000 }
    ),
    true
  );

  assert.equal(
    await checkEntitlement(
      { isPremium: true },
      { premiumExpiryDate: NOW - 1 }
    ),
    false
  );

  assert.equal(
    await checkEntitlement({ isPremium: true }, undefined),
    false
  );

  assert.equal(
    await checkEntitlement(
      { isPremium: true },
      { premiumExpiryDate: "1800000100000" }
    ),
    false
  );

  assert.equal(
    await checkEntitlement(
      { premiumStatus: true },
      { premiumExpiryDate: NOW + 86_400_000 }
    ),
    true
  );

  assert.equal(
    await checkEntitlement(
      { isPremium: false, subscriptionStatus: "expired" },
      { premiumExpiryDate: NOW + 86_400_000 }
    ),
    false
  );
});
