package com.byd.spi.ipc.cursor;

import android.database.MatrixCursor;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;

public class BinderCursor extends MatrixCursor {

    public static final String KEY_BINDER = "binder";

    public BinderCursor(String[] columnNames) {
        super(columnNames);
    }

    public static class BinderParcelable implements Parcelable {
        private IBinder mBinder;

        public BinderParcelable(IBinder binder) {
            this.mBinder = binder;
        }

        public BinderParcelable(Parcel source) {
            this.mBinder = source.readStrongBinder();
        }

        public IBinder getBinder() {
            return mBinder;
        }

        @Override
        public int describeContents() {
            return 0;
        }

        @Override
        public void writeToParcel(Parcel dest, int flags) {
            dest.writeStrongBinder(mBinder);
        }

        public static final Parcelable.Creator<BinderParcelable> CREATOR =
                new Parcelable.Creator<BinderParcelable>() {
                    @Override
                    public BinderParcelable createFromParcel(Parcel source) {
                        return new BinderParcelable(source);
                    }

                    @Override
                    public BinderParcelable[] newArray(int size) {
                        return new BinderParcelable[size];
                    }
                };
    }
}